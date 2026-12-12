from pathlib import Path
import tempfile
import time
import unittest

from config import PARSER_VERSION, Settings
from llm import (
    MAX_RSS_TRANSCRIPT_CHARS,
    SYSTEM_PROMPT,
    _raise_for_provider_error,
    build_user_prompt,
    extract_json_object,
    parse_timestamp_value,
    sanitize_skips,
)
from transcriber import Segment, fill_transcript_holes, find_transcript_holes, segments_to_prompt_text, segments_to_vtt


class SkipServerCoreTests(unittest.TestCase):
    def test_segments_to_vtt_formatting(self) -> None:
        segments = [
            Segment(start_ms=0, end_ms=5250, text="Welcome to the show"),
            Segment(start_ms=3661005, end_ms=3665500, text="Thanks for listening"),
        ]
        vtt = segments_to_vtt(segments)
        self.assertTrue(vtt.startswith("WEBVTT\n\n"))
        self.assertIn("00:00:00.000 --> 00:00:05.250\nWelcome to the show", vtt)
        self.assertIn("01:01:01.005 --> 01:01:05.500\nThanks for listening", vtt)

    def test_segments_to_prompt_text(self) -> None:
        segments = [
            Segment(start_ms=65000, end_ms=72940, text="Use promo code TEST"),
            Segment(start_ms=3599960, end_ms=3661540, text="Produced by Jane Doe"),
        ]
        self.assertEqual(
            segments_to_prompt_text(segments),
            "[01:05.0-01:12.9] Use promo code TEST\n[01:00:00.0-01:01:01.5] Produced by Jane Doe",
        )

    def test_find_transcript_holes_detects_gaps_and_sparse_segments(self) -> None:
        dense = "x" * 150
        segments = [
            {"start": 0.0, "end": 10.0, "text": dense},
            {"start": 30.0, "end": 60.0, "text": "We'll see you next time."},
            {"start": 60.0, "end": 70.0, "text": dense},
            {"start": 76.0, "end": 86.0, "text": dense},
        ]
        self.assertEqual(find_transcript_holes(segments, 100.0), [(10.0, 60.0), (86.0, 100.0)])
        self.assertEqual(find_transcript_holes(segments[2:], 90.0)[0], (0.0, 60.0))

    def test_fill_transcript_holes_replaces_dropped_ad(self) -> None:
        dense = "x" * 450
        segments = [
            {"start": 0.0, "end": 30.0, "text": dense},
            {"start": 30.0, "end": 60.0, "text": "We'll see you next time."},
            {"start": 60.0, "end": 90.0, "text": dense},
        ]

        def transcribe_range(start: float, end: float):
            if start != 35.0:
                return [{"start": start, "end": end, "text": "Thank you."}]
            return [{"start": 35.0, "end": 60.5, "text": "Sponsored by Pacific Life Insurance." * 5}]

        filled = fill_transcript_holes(segments, 90.0, transcribe_range)
        self.assertEqual(len(filled), 3)
        self.assertIn("Pacific Life", filled[1]["text"])
        self.assertEqual((filled[1]["start"], filled[1]["end"]), (35.0, 60.0))

    def test_fill_transcript_holes_keeps_original_when_retry_finds_nothing(self) -> None:
        segments = [{"start": 0.0, "end": 30.0, "text": "Theme music."}]
        filled = fill_transcript_holes(
            segments, 30.0, lambda start, end: [{"start": start, "end": end, "text": "Thank you."}]
        )
        self.assertEqual(filled, segments)

    def test_parse_timestamp_value_handles_ms_and_strings(self) -> None:
        self.assertEqual(parse_timestamp_value(12500), 12500)
        self.assertEqual(parse_timestamp_value("12500"), 12500)
        self.assertEqual(parse_timestamp_value("01:02.500"), 62500)
        self.assertEqual(parse_timestamp_value("1:01:02.05"), 3662050)
        self.assertIsNone(parse_timestamp_value("invalid"))

    def test_sanitize_skips_filters_short_clamps_and_merges(self) -> None:
        raw = [
            {"startMs": 1000, "endMs": 3000, "label": "ad", "summary": "too short"},
            {"startMs": 10000, "endMs": 30000, "label": "sponsor", "summary": "Acme"},
            {"startMs": 34000, "endMs": 50000, "label": "sponsor", "summary": "Beta"},
            {"startMs": 95000, "endMs": 120000, "label": "outro", "summary": "End"},
        ]
        cleaned = sanitize_skips(raw, duration_ms=105000)
        self.assertEqual(len(cleaned), 2)
        self.assertEqual(cleaned[0].start_ms, 10000)
        self.assertEqual(cleaned[0].end_ms, 50000)
        self.assertIn("Acme", cleaned[0].summary)
        self.assertIn("Beta", cleaned[0].summary)
        self.assertEqual(cleaned[1].start_ms, 95000)
        self.assertEqual(cleaned[1].end_ms, 105000)

    def test_sanitize_skips_merges_short_trailing_tag_before_filtering(self) -> None:
        raw = [
            {"start": "01:00.0", "end": "01:30.0", "label": "sponsor", "summary": "Acme"},
            {"start": "01:30.0", "end": "01:33.5", "label": "promo", "summary": "Acme tagline"},
            {"start": "03:00.0", "end": "03:02.5", "label": "ad", "summary": "isolated short"},
        ]
        cleaned = sanitize_skips(raw, duration_ms=300000)
        self.assertEqual(len(cleaned), 1)
        self.assertEqual(cleaned[0].start_ms, 60000)
        self.assertEqual(cleaned[0].end_ms, 93500)
        self.assertIn("Acme tagline", cleaned[0].summary)

    def test_sanitize_skips_snaps_end_and_bridges_trailing_ad_gap(self) -> None:
        whisper = [
            Segment(start_ms=60000, end_ms=64800, text="Sponsored by Acme."),
            Segment(start_ms=64800, end_ms=67900, text="Terms apply."),
            Segment(start_ms=71200, end_ms=76000, text="Welcome back to the show."),
            Segment(start_ms=120000, end_ms=128000, text="Visit beta.com. Now back to our story today."),
            Segment(start_ms=150000, end_ms=180000, text="Pre-roll ad for Gamma."),
            Segment(start_ms=200000, end_ms=206000, text="Hello everyone after theme song."),
        ]
        raw = [
            {"start": "01:00.0", "end": "01:07.0", "label": "sponsor", "summary": "Acme"},
            {"start": "02:00.0", "end": "02:02.0", "label": "ad", "summary": "Beta"},
            {"start": "02:30.0", "end": "03:00.0", "label": "ad", "summary": "Gamma"},
        ]
        cleaned = sanitize_skips(raw, duration_ms=250000, min_duration_ms=1000, whisper_segments=whisper)
        self.assertEqual(len(cleaned), 3)
        self.assertEqual(cleaned[0].start_ms, 60000)
        self.assertEqual(cleaned[0].end_ms, 70950)
        self.assertEqual(cleaned[1].start_ms, 120000)
        self.assertEqual(cleaned[1].end_ms, 122000)
        self.assertEqual(cleaned[2].start_ms, 150000)
        self.assertEqual(cleaned[2].end_ms, 180000)

    def test_sanitize_skips_credits_tail_extension_and_stinger_preservation(self) -> None:
        self.assertIn('"credits"', SYSTEM_PROMPT)
        whisper_tail = [
            Segment(start_ms=1740000, end_ms=1782000, text="Produced by Jane Doe. Music by Alex Lee."),
        ]
        credits_tail = sanitize_skips(
            [{"start": "29:00.0", "end": "29:42.0", "label": "credits", "summary": "Production credits"}],
            duration_ms=1800000,
            whisper_segments=whisper_tail,
        )
        self.assertEqual(len(credits_tail), 1)
        self.assertEqual(credits_tail[0].label, "credits")
        self.assertEqual(credits_tail[0].end_ms, 1800000)

        whisper_stinger = [
            Segment(start_ms=1740000, end_ms=1770000, text="Produced by Jane Doe. Edited by John Smith."),
            Segment(start_ms=1773000, end_ms=1795000, text="Wait, is the mic still on?"),
        ]
        credits_stinger = sanitize_skips(
            [{"start": "29:00.0", "end": "29:30.0", "label": "credits", "summary": "Production credits"}],
            duration_ms=1800000,
            whisper_segments=whisper_stinger,
        )
        self.assertEqual(len(credits_stinger), 1)
        self.assertEqual(credits_stinger[0].end_ms, 1772750)

    def test_extract_json_object_strips_code_fences(self) -> None:
        parsed = extract_json_object('```json\n{"skips": [{"startMs": 0, "endMs": 10000}]}\n```')
        self.assertEqual(len(parsed["skips"]), 1)

    def test_build_user_prompt_notes_truncated_rss_transcript(self) -> None:
        segments = [Segment(start_ms=0, end_ms=5000, text="Hello")]
        full_rss = "a" * 50000
        full_prompt = build_user_prompt("Show", "Ep", "", 60000, segments, full_rss)
        self.assertIn(full_rss, full_prompt)
        self.assertNotIn("truncated", full_prompt)

        long_rss = "b" * (MAX_RSS_TRANSCRIPT_CHARS + 500)
        trunc_prompt = build_user_prompt("Show", "Ep", "", 60000, segments, long_rss)
        self.assertIn("do not treat audio after the truncation point as absent", trunc_prompt)
        self.assertNotIn("b" * (MAX_RSS_TRANSCRIPT_CHARS + 1), trunc_prompt)

    def test_raise_for_provider_error_extracts_message(self) -> None:
        class FakeResponse:
            is_success = False
            status_code = 429
            text = '{"error": {"message": "You have no credits remaining."}}'

            def json(self):
                return {"error": {"message": "You have no credits remaining.", "code": "credit_balance_exhausted"}}

            def raise_for_status(self):
                raise AssertionError("should have raised RuntimeError with detail")

        with self.assertRaises(RuntimeError) as ctx:
            _raise_for_provider_error("OpenAI", FakeResponse())
        self.assertIn("OpenAI HTTP 429", str(ctx.exception))
        self.assertIn("You have no credits remaining.", str(ctx.exception))

    def test_fastapi_chunked_job_flow_if_installed(self) -> None:
        try:
            from fastapi.testclient import TestClient
            from app import create_app
            from llm import SkipSegment
        except ImportError:
            self.skipTest("fastapi not installed in system python")

        with tempfile.TemporaryDirectory() as tmpdir:
            settings = Settings(
                host="127.0.0.1",
                port=8787,
                llm_provider="openai",
                openai_model="gpt-5-nano",
                gemini_model="gemini-2.5-flash-lite",
                whisper_model="test-whisper",
                use_keychain=False,
                job_ttl_seconds=3600,
                max_upload_bytes=1024 * 1024,
                work_dir=Path(tmpdir),
                server_token="secret-token",
                openai_api_key="test-key",
                gemini_api_key="",
            )

            def fake_transcribe(audio_path: Path, model_name: str):
                self.assertEqual(audio_path.read_bytes(), b"hello-world")
                return [Segment(start_ms=0, end_ms=30000, text="Sponsored by TestCo")]

            def fake_detect(*args, **kwargs):
                return [SkipSegment(start_ms=0, end_ms=30000, label="sponsor", summary="TestCo")]

            app = create_app(settings=settings, transcribe_fn=fake_transcribe, detect_fn=fake_detect)
            try:
                client = TestClient(app)
                self.assertEqual(client.get("/health").status_code, 401)
                headers = {"Authorization": "Bearer secret-token"}
                health = client.get("/health", headers=headers)
                self.assertEqual(health.status_code, 200)
                self.assertEqual(health.json()["provider"], "openai")
                self.assertEqual(health.json()["parserVersion"], PARSER_VERSION)

                created = client.post(
                    "/jobs",
                    headers=headers,
                    json={"feedTitle": "Show", "episodeTitle": "Ep 1", "durationMs": 60000},
                )
                job_id = created.json()["jobId"]
                self.assertEqual(client.put(f"/jobs/{job_id}/chunk", headers=headers, content=b"hello-").status_code, 200)
                self.assertEqual(client.put(f"/jobs/{job_id}/chunk", headers=headers, content=b"world").status_code, 200)
                self.assertEqual(client.post(f"/jobs/{job_id}/finalize", headers=headers).status_code, 200)

                result = None
                for _ in range(40):
                    resp = client.get(f"/jobs/{job_id}", headers=headers).json()
                    if resp["status"] == "done":
                        result = resp
                        break
                    time.sleep(0.05)

                self.assertIsNotNone(result)
                self.assertEqual(len(result["skips"]), 1)
                self.assertEqual(result["skips"][0]["endMs"], 30000)
                self.assertEqual(result["parserVersion"], PARSER_VERSION)
                self.assertTrue(result["transcriptVtt"].startswith("WEBVTT"))
                self.assertEqual(list(Path(tmpdir).iterdir()), [])
            finally:
                app.state.skip_state.stop()

    def test_priority_job_skips_queue_if_installed(self) -> None:
        try:
            from fastapi.testclient import TestClient
            from app import create_app
            from llm import SkipSegment
            import threading
        except ImportError:
            self.skipTest("fastapi not installed in system python")

        with tempfile.TemporaryDirectory() as tmpdir:
            settings = Settings(
                host="127.0.0.1",
                port=8787,
                llm_provider="openai",
                openai_model="gpt-5-nano",
                gemini_model="gemini-2.5-flash-lite",
                whisper_model="test-whisper",
                use_keychain=False,
                job_ttl_seconds=3600,
                max_upload_bytes=1024 * 1024,
                work_dir=Path(tmpdir),
                server_token="",
                openai_api_key="test-key",
                gemini_api_key="",
            )

            started_first = threading.Event()
            release_first = threading.Event()
            processed_order = []

            def fake_transcribe(audio_path: Path, model_name: str):
                content = audio_path.read_bytes().decode("utf-8")
                processed_order.append(content)
                if content == "first":
                    started_first.set()
                    release_first.wait(timeout=5.0)
                return [Segment(start_ms=0, end_ms=10000, text=content)]

            def fake_detect(*args, **kwargs):
                return [SkipSegment(start_ms=0, end_ms=10000, label="ad", summary="test")]

            app = create_app(settings=settings, transcribe_fn=fake_transcribe, detect_fn=fake_detect)
            try:
                client = TestClient(app)

                def submit(label: str, priority: bool = False) -> str:
                    created = client.post(
                        "/jobs",
                        json={"episodeTitle": label, "durationMs": 60000, "priority": priority},
                    )
                    job_id = created.json()["jobId"]
                    client.put(f"/jobs/{job_id}/chunk", content=label.encode("utf-8"))
                    client.post(f"/jobs/{job_id}/finalize")
                    return job_id

                id_first = submit("first", priority=False)
                self.assertTrue(started_first.wait(timeout=5.0))
                id_normal = submit("normal", priority=False)
                id_urgent = submit("urgent", priority=True)
                release_first.set()

                for job_id in (id_first, id_normal, id_urgent):
                    for _ in range(100):
                        if client.get(f"/jobs/{job_id}").json()["status"] == "done":
                            break
                        time.sleep(0.02)

                self.assertEqual(processed_order, ["first", "urgent", "normal"])
            finally:
                app.state.skip_state.stop()

    def test_cleanup_removes_stale_uploading_jobs_if_installed(self) -> None:
        try:
            from fastapi.testclient import TestClient
            from app import create_app
        except ImportError:
            self.skipTest("fastapi not installed in system python")

        with tempfile.TemporaryDirectory() as tmpdir:
            settings = Settings(
                host="127.0.0.1",
                port=8787,
                llm_provider="openai",
                openai_model="gpt-5-nano",
                gemini_model="gemini-2.5-flash-lite",
                whisper_model="test-whisper",
                use_keychain=False,
                job_ttl_seconds=1,
                max_upload_bytes=1024 * 1024,
                work_dir=Path(tmpdir),
                server_token="",
                openai_api_key="test-key",
                gemini_api_key="",
            )
            app = create_app(settings=settings)
            try:
                client = TestClient(app)
                created = client.post("/jobs", json={"episodeTitle": "Abandoned", "durationMs": 60000})
                job_id = created.json()["jobId"]
                client.put(f"/jobs/{job_id}/chunk", content=b"partial")
                app.state.skip_state.jobs[job_id].updated_at = time.time() - 10
                app.state.skip_state.cleanup_expired_jobs()
                self.assertNotIn(job_id, app.state.skip_state.jobs)
                self.assertEqual(list(Path(tmpdir).iterdir()), [])
            finally:
                app.state.skip_state.stop()

    def test_episode_key_deduplicates_unless_forced_if_installed(self) -> None:
        try:
            from fastapi.testclient import TestClient
            from app import create_app
            from llm import SkipSegment
        except ImportError:
            self.skipTest("fastapi not installed in system python")

        with tempfile.TemporaryDirectory() as tmpdir:
            settings = Settings(
                host="127.0.0.1",
                port=8787,
                llm_provider="openai",
                openai_model="gpt-5-nano",
                gemini_model="gemini-2.5-flash-lite",
                whisper_model="test-whisper",
                use_keychain=False,
                job_ttl_seconds=3600,
                max_upload_bytes=1024 * 1024,
                work_dir=Path(tmpdir),
                server_token="",
                openai_api_key="test-key",
                gemini_api_key="",
            )
            transcribe_calls = []

            def fake_transcribe(audio_path: Path, model_name: str):
                transcribe_calls.append(audio_path.name)
                return [Segment(start_ms=0, end_ms=10000, text="Ad break")]

            def fake_detect(*args, **kwargs):
                return [SkipSegment(start_ms=0, end_ms=10000, label="ad", summary="test")]

            app = create_app(settings=settings, transcribe_fn=fake_transcribe, detect_fn=fake_detect)
            try:
                client = TestClient(app)
                first = client.post(
                    "/jobs",
                    json={"episodeTitle": "Ep", "episodeKey": "show|ep|60000|10", "durationMs": 60000},
                ).json()
                self.assertFalse(first["alreadyUploaded"])
                job_id = first["jobId"]
                client.put(f"/jobs/{job_id}/chunk", content=b"0123456789")
                client.post(f"/jobs/{job_id}/finalize")
                for _ in range(50):
                    if client.get(f"/jobs/{job_id}").json()["status"] == "done":
                        break
                    time.sleep(0.02)

                dup = client.post(
                    "/jobs",
                    json={"episodeTitle": "Ep", "episodeKey": "show|ep|60000|10", "durationMs": 60000},
                ).json()
                self.assertTrue(dup["alreadyUploaded"])
                self.assertEqual(dup["jobId"], job_id)
                self.assertEqual(dup["status"], "done")
                self.assertEqual(len(transcribe_calls), 1)

                forced = client.post(
                    "/jobs",
                    json={"episodeTitle": "Ep", "episodeKey": "show|ep|60000|10", "durationMs": 60000, "force": True},
                ).json()
                self.assertFalse(forced["alreadyUploaded"])
                self.assertNotEqual(forced["jobId"], job_id)
            finally:
                app.state.skip_state.stop()


if __name__ == "__main__":
    unittest.main()
