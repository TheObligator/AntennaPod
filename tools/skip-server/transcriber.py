from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Dict, List, Tuple
import json
import subprocess
import sys

SAMPLE_RATE = 16000
MIN_HOLE_SECONDS = 8.0
MIN_CHARS_PER_SECOND = 8.0
MIN_RECOVERED_CHARS = 20
RETRY_OFFSETS_SECONDS = (-10.0, 5.0, -5.0)


@dataclass(frozen=True)
class Segment:
    start_ms: int
    end_ms: int
    text: str


def _format_vtt_timestamp(ms: int) -> str:
    clamped = max(0, int(ms))
    hours = clamped // 3600000
    minutes = (clamped % 3600000) // 60000
    seconds = (clamped % 60000) // 1000
    millis = clamped % 1000
    return f"{hours:02d}:{minutes:02d}:{seconds:02d}.{millis:03d}"


def _format_prompt_timestamp(ms: int) -> str:
    clamped = max(0, int(ms))
    tenths = (clamped + 50) // 100
    hours = tenths // 36000
    minutes = (tenths % 36000) // 600
    seconds = (tenths % 600) // 10
    frac = tenths % 10
    if hours > 0:
        return f"{hours:02d}:{minutes:02d}:{seconds:02d}.{frac}"
    return f"{minutes:02d}:{seconds:02d}.{frac}"


def segments_to_vtt(segments: List[Segment]) -> str:
    lines = ["WEBVTT", ""]
    for seg in segments:
        text = seg.text.strip()
        if not text:
            continue
        lines.append(f"{_format_vtt_timestamp(seg.start_ms)} --> {_format_vtt_timestamp(seg.end_ms)}")
        lines.append(text)
        lines.append("")
    return "\n".join(lines).strip() + "\n"


def segments_to_prompt_text(segments: List[Segment]) -> str:
    lines = []
    for seg in segments:
        text = seg.text.strip()
        if not text:
            continue
        lines.append(f"[{_format_prompt_timestamp(seg.start_ms)}-{_format_prompt_timestamp(seg.end_ms)}] {text}")
    return "\n".join(lines)


def transcribe_in_subprocess(audio_path: Path, model_name: str) -> List[Segment]:
    worker_script = Path(__file__).resolve()
    cmd = ["nice", "-n", "10", sys.executable, str(worker_script), str(audio_path), model_name]
    result = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if result.returncode != 0:
        raise RuntimeError(f"Whisper worker failed ({result.returncode}): {result.stderr.strip()}")
    payload = json.loads(result.stdout)
    segments: List[Segment] = []
    for item in payload:
        text = str(item.get("text", "")).strip()
        if not text:
            continue
        start_ms = int(round(float(item.get("start", 0.0)) * 1000.0))
        end_ms = int(round(float(item.get("end", 0.0)) * 1000.0))
        if end_ms > start_ms:
            segments.append(Segment(start_ms=start_ms, end_ms=end_ms, text=text))
    return segments


def _count_chars(segments: List[Dict[str, Any]]) -> int:
    return sum(len(seg["text"]) for seg in segments)


def find_transcript_holes(segments: List[Dict[str, Any]], duration: float) -> List[Tuple[float, float]]:
    holes: List[Tuple[float, float]] = []

    def add_hole(start: float, end: float) -> None:
        if holes and start <= holes[-1][1]:
            holes[-1] = (holes[-1][0], max(holes[-1][1], end))
        else:
            holes.append((start, end))

    covered_until = 0.0
    for seg in segments:
        if seg["start"] - covered_until >= MIN_HOLE_SECONDS:
            add_hole(covered_until, seg["start"])
        length = seg["end"] - seg["start"]
        if length >= MIN_HOLE_SECONDS and len(seg["text"]) < length * MIN_CHARS_PER_SECOND:
            add_hole(seg["start"], seg["end"])
        covered_until = max(covered_until, seg["end"])
    if duration - covered_until >= MIN_HOLE_SECONDS:
        add_hole(covered_until, duration)
    return holes


def fill_transcript_holes(
    segments: List[Dict[str, Any]],
    duration: float,
    transcribe_range: Callable[[float, float], List[Dict[str, Any]]],
) -> List[Dict[str, Any]]:
    result = list(segments)
    for hole_start, hole_end in find_transcript_holes(segments, duration):

        def in_hole(seg: Dict[str, Any]) -> bool:
            return hole_start <= (seg["start"] + seg["end"]) / 2 <= hole_end

        best: List[Dict[str, Any]] = []
        for offset in RETRY_OFFSETS_SECONDS:
            retried = transcribe_range(max(0.0, hole_start + offset), hole_end)
            candidate = [
                {**seg, "start": max(hole_start, seg["start"]), "end": min(hole_end, seg["end"])}
                for seg in retried
                if in_hole(seg)
            ]
            if _count_chars(candidate) > _count_chars(best):
                best = candidate
        existing = [seg for seg in result if in_hole(seg)]
        if _count_chars(best) >= _count_chars(existing) + MIN_RECOVERED_CHARS:
            result = [seg for seg in result if not in_hole(seg)] + best
            result.sort(key=lambda seg: seg["start"])
    return result


def _run_worker(audio_path: str, model_name: str) -> None:
    import mlx_whisper
    from mlx_whisper.audio import load_audio

    audio = load_audio(audio_path)
    duration = len(audio) / SAMPLE_RATE
    language = None

    def transcribe_range(start: float, end: float) -> List[Dict[str, Any]]:
        nonlocal language
        output: Dict[str, Any] = mlx_whisper.transcribe(
            audio[int(start * SAMPLE_RATE):int(end * SAMPLE_RATE)],
            path_or_hf_repo=model_name,
            condition_on_previous_text=False,
            language=language,
        )
        language = output.get("language")
        return [
            {
                "start": start + float(seg.get("start", 0.0)),
                "end": start + float(seg.get("end", 0.0)),
                "text": str(seg.get("text", "")).strip(),
            }
            for seg in output.get("segments", [])
            if str(seg.get("text", "")).strip()
        ]

    compact = fill_transcript_holes(transcribe_range(0.0, duration), duration, transcribe_range)
    sys.stdout.write(json.dumps(compact))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.stderr.write("Usage: python transcriber.py <audio_path> <model_name>\n")
        sys.exit(2)
    _run_worker(sys.argv[1], sys.argv[2])
