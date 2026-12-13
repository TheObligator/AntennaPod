from dataclasses import dataclass
from typing import Any, Dict, List, Optional
import json
import re

from config import Settings
from transcriber import Segment, segments_to_prompt_text


SYSTEM_PROMPT = (
    "You identify podcast segments that should be automatically skipped during playback: "
    "sponsor reads, pre-roll/mid-roll/post-roll ads, dynamic ad insertions, dedicated promo spots, "
    "and episode credits. "
    "Use the Whisper transcript timestamps as the source of truth because they match the actual audio file. "
    "If an RSS transcript is also provided, segments spoken in the Whisper transcript that are absent from "
    "the RSS transcript are very likely dynamically inserted ads. "
    "Mark opening or closing production credits with label \"credits\": staff, producer, editor, host, "
    "sound-design, music, or network roll calls, copyright notices, and closing boilerplate that accompanies "
    "credits (such as \"produced by\", \"edited by\", \"music by\", \"a production of\"). "
    "Be conservative: never mark genuine podcast discussion, interviews, news, closing commentary or banter "
    "that is still part of the episode content, or casual mentions of brands that are part of the show topic. "
    "Ads usually run back to back in breaks at the start, middle and end of the episode. "
    "Report every ad or credits block as its own entry, even when several different sponsors or credits follow each other. "
    "Each entry must cover the entire segment from start to finish: \"start\" is the start timestamp of its first "
    "transcript line (such as \"is sponsored by\" or \"produced by\") and \"end\" is the END timestamp (the second "
    "timestamp in [start-end]) of its very last line, including any call to action, URL, promo code, brand slogan/tagline, "
    "legal disclaimer, sponsor thank-you, or short break-return bumper, right before the next ad or the show resumes. "
    "Copy timestamps directly from the Whisper transcript (e.g. \"00:12.0\", \"01:08.5\"). "
    "Return ONLY valid JSON with the shape: "
    '{"skips": [{"start": "00:12.0", "end": "01:08.5", "label": "sponsor", "summary": "Short brand or ad note"}]}. '
    'Valid labels are "sponsor", "ad", "promo", "credits", "intro", "outro". '
    "If there are no skippable segments, return {\"skips\": []}."
)

TIMESTAMP_RE = re.compile(r"^(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?$")
MERGE_GAP_MS = 5000
MAX_END_SNAP_MS = 1500
MAX_TRAILING_GAP_MS = 6000
RESUME_LEAD_IN_MS = 250
MAX_EPISODE_TAIL_MS = 15000
MAX_CREDITS_TAIL_MS = 30000
MAX_RSS_TRANSCRIPT_CHARS = 120000


@dataclass(frozen=True)
class SkipSegment:
    start_ms: int
    end_ms: int
    label: str
    summary: str

    def to_dict(self) -> Dict[str, Any]:
        return {
            "startMs": self.start_ms,
            "endMs": self.end_ms,
            "label": self.label,
            "summary": self.summary,
        }


def build_user_prompt(
    feed_title: str,
    episode_title: str,
    description: str,
    duration_ms: int,
    whisper_segments: List[Segment],
    rss_transcript: Optional[str],
) -> str:
    parts = [
        f"Podcast: {feed_title or 'Unknown'}",
        f"Episode: {episode_title or 'Unknown'}",
        f"DurationMs: {duration_ms}",
    ]
    if description:
        trimmed_desc = description.strip()[:2000]
        parts.append(f"ShowNotes:\n{trimmed_desc}")
    parts.append("WhisperTranscript (source-of-truth timestamps):\n" + segments_to_prompt_text(whisper_segments))
    if rss_transcript and rss_transcript.strip():
        trimmed_rss = rss_transcript.strip()
        if len(trimmed_rss) > MAX_RSS_TRANSCRIPT_CHARS:
            parts.append(
                "RssTranscript (reference from feed; truncated to the start of the episode — "
                "do not treat audio after the truncation point as absent from the feed):\n"
                + trimmed_rss[:MAX_RSS_TRANSCRIPT_CHARS]
            )
        else:
            parts.append("RssTranscript (reference from feed; may omit dynamic ads):\n" + trimmed_rss)
    return "\n\n".join(parts)


def parse_timestamp_value(value: Any) -> Optional[int]:
    if isinstance(value, bool):
        return None
    if isinstance(value, (int, float)):
        return int(round(value))
    if isinstance(value, str):
        raw = value.strip()
        if raw.isdigit():
            return int(raw)
        match = TIMESTAMP_RE.match(raw)
        if match:
            hours = int(match.group(1) or 0)
            minutes = int(match.group(2))
            seconds = int(match.group(3))
            millis = int((match.group(4) or "0").ljust(3, "0"))
            return ((hours * 3600 + minutes * 60 + seconds) * 1000) + millis
    return None


def _merge_skips(segments: List[SkipSegment], merge_gap_ms: int = MERGE_GAP_MS) -> List[SkipSegment]:
    ordered = sorted(segments, key=lambda s: s.start_ms)
    merged: List[SkipSegment] = []
    for seg in ordered:
        if merged and seg.start_ms <= merged[-1].end_ms + merge_gap_ms:
            prev = merged[-1]
            combined_summary = prev.summary
            if seg.summary and seg.summary not in prev.summary:
                combined_summary = f"{prev.summary}; {seg.summary}" if prev.summary else seg.summary
            merged[-1] = SkipSegment(
                start_ms=prev.start_ms,
                end_ms=max(prev.end_ms, seg.end_ms),
                label=prev.label,
                summary=combined_summary[:120],
            )
        else:
            merged.append(seg)
    return merged


def _align_end_to_transcript(
    end_ms: int,
    label: str,
    duration_ms: int,
    ordered_whisper: List[Segment],
) -> int:
    snapped_end = end_ms
    for seg in ordered_whisper:
        if seg.start_ms < end_ms < seg.end_ms:
            remaining = seg.end_ms - end_ms
            if remaining <= MAX_END_SNAP_MS and (end_ms - seg.start_ms) >= (seg.end_ms - seg.start_ms) * 0.5:
                snapped_end = max(snapped_end, seg.end_ms)
    end_ms = snapped_end

    if any(seg.start_ms < end_ms < seg.end_ms for seg in ordered_whisper):
        return min(duration_ms, end_ms) if duration_ms > 0 else end_ms

    next_start: Optional[int] = None
    for seg in ordered_whisper:
        if seg.start_ms >= end_ms:
            next_start = seg.start_ms
            break

    if next_start is not None:
        gap = next_start - end_ms
        if 0 < gap <= MAX_TRAILING_GAP_MS:
            end_ms = max(end_ms, next_start - RESUME_LEAD_IN_MS)
    elif duration_ms > end_ms:
        max_tail = MAX_CREDITS_TAIL_MS if label in ("credits", "outro") else MAX_EPISODE_TAIL_MS
        if duration_ms - end_ms <= max_tail:
            end_ms = duration_ms

    return min(duration_ms, end_ms) if duration_ms > 0 else end_ms


def sanitize_skips(
    raw_skips: List[Dict[str, Any]],
    duration_ms: int,
    min_duration_ms: int = 5000,
    whisper_segments: Optional[List[Segment]] = None,
) -> List[SkipSegment]:
    parsed: List[SkipSegment] = []
    for item in raw_skips:
        if not isinstance(item, dict):
            continue
        raw_start = next((item[k] for k in ("startMs", "start_ms", "start") if item.get(k) is not None), None)
        raw_end = next((item[k] for k in ("endMs", "end_ms", "end") if item.get(k) is not None), None)
        start_ms = parse_timestamp_value(raw_start)
        end_ms = parse_timestamp_value(raw_end)
        if start_ms is None or end_ms is None:
            continue
        start_ms = max(0, start_ms)
        if duration_ms > 0:
            end_ms = min(duration_ms, end_ms)
        if end_ms <= start_ms:
            continue
        label = str(item.get("label", "ad")).strip().lower() or "ad"
        summary = str(item.get("summary", "")).strip()[:120]
        parsed.append(SkipSegment(start_ms=start_ms, end_ms=end_ms, label=label, summary=summary))

    merged = [seg for seg in _merge_skips(parsed) if seg.end_ms - seg.start_ms >= min_duration_ms]
    if not whisper_segments:
        return merged

    ordered_whisper = sorted(whisper_segments, key=lambda s: (s.start_ms, s.end_ms))
    aligned = [
        SkipSegment(
            start_ms=seg.start_ms,
            end_ms=_align_end_to_transcript(seg.end_ms, seg.label, duration_ms, ordered_whisper),
            label=seg.label,
            summary=seg.summary,
        )
        for seg in merged
    ]
    return _merge_skips(aligned)


def extract_json_object(content: str) -> Dict[str, Any]:
    text = content.strip()
    if text.startswith("```"):
        text = re.sub(r"^```(?:json)?\s*", "", text)
        text = re.sub(r"\s*```$", "", text)
    return json.loads(text)


def _raise_for_provider_error(provider: str, response: Any) -> None:
    if response.is_success:
        return
    detail = ""
    try:
        payload = response.json()
        err = payload.get("error")
        if isinstance(err, dict):
            detail = str(err.get("message") or err.get("code") or "").strip()
        elif isinstance(err, str):
            detail = err.strip()
    except Exception:
        detail = response.text.strip()[:200]
    if detail:
        raise RuntimeError(f"{provider} HTTP {response.status_code}: {detail}")
    response.raise_for_status()


def _call_openai(settings: Settings, user_prompt: str) -> Dict[str, Any]:
    import httpx

    if not settings.openai_api_key:
        raise RuntimeError("Missing OPENAI_API_KEY (set env var or store in macOS Keychain)")
    headers = {
        "Authorization": f"Bearer {settings.openai_api_key}",
        "Content-Type": "application/json",
    }
    body = {
        "model": settings.openai_model,
        "response_format": {"type": "json_object"},
        "messages": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": user_prompt},
        ],
    }
    if settings.openai_reasoning_effort:
        body["reasoning_effort"] = settings.openai_reasoning_effort
    with httpx.Client(timeout=120.0) as client:
        response = client.post("https://api.openai.com/v1/chat/completions", headers=headers, json=body)
        _raise_for_provider_error("OpenAI", response)
        data = response.json()
    content = data["choices"][0]["message"]["content"]
    return extract_json_object(content)


def _call_gemini(settings: Settings, user_prompt: str) -> Dict[str, Any]:
    import httpx

    if not settings.gemini_api_key:
        raise RuntimeError("Missing GEMINI_API_KEY (set env var or store in macOS Keychain)")
    url = (
        f"https://generativelanguage.googleapis.com/v1beta/models/"
        f"{settings.gemini_model}:generateContent"
    )
    headers = {
        "x-goog-api-key": settings.gemini_api_key,
        "Content-Type": "application/json",
    }
    body = {
        "system_instruction": {"parts": [{"text": SYSTEM_PROMPT}]},
        "contents": [{"role": "user", "parts": [{"text": user_prompt}]}],
        "generationConfig": {"responseMimeType": "application/json"},
    }
    with httpx.Client(timeout=120.0) as client:
        response = client.post(url, headers=headers, json=body)
        _raise_for_provider_error("Gemini", response)
        data = response.json()
    content = data["candidates"][0]["content"]["parts"][0]["text"]
    return extract_json_object(content)


def detect_skips(
    settings: Settings,
    feed_title: str,
    episode_title: str,
    description: str,
    duration_ms: int,
    whisper_segments: List[Segment],
    rss_transcript: Optional[str],
) -> List[SkipSegment]:
    if not whisper_segments:
        return []
    user_prompt = build_user_prompt(
        feed_title=feed_title,
        episode_title=episode_title,
        description=description,
        duration_ms=duration_ms,
        whisper_segments=whisper_segments,
        rss_transcript=rss_transcript,
    )
    if settings.llm_provider == "gemini":
        result = _call_gemini(settings, user_prompt)
    else:
        result = _call_openai(settings, user_prompt)
    raw_skips = result.get("skips", [])
    if not isinstance(raw_skips, list):
        return []
    max_whisper_end = max(seg.end_ms for seg in whisper_segments)
    inferred_duration = max(duration_ms, max_whisper_end) if duration_ms > 0 else max_whisper_end
    return sanitize_skips(raw_skips, inferred_duration, whisper_segments=whisper_segments)
