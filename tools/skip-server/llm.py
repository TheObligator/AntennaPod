from dataclasses import dataclass
from typing import Any, Dict, List, Optional
import json
import re

from config import Settings
from transcriber import Segment, segments_to_prompt_text


SYSTEM_PROMPT = (
    "You identify podcast segments that should be automatically skipped during playback: "
    "sponsor reads, pre-roll/mid-roll/post-roll ads, dynamic ad insertions, and dedicated promo spots. "
    "Use the Whisper transcript timestamps as the source of truth because they match the actual audio file. "
    "If an RSS transcript is also provided, segments spoken in the Whisper transcript that are absent from "
    "the RSS transcript are very likely dynamically inserted ads. "
    "Be conservative: never mark genuine podcast discussion, interviews, news, or casual mentions of brands "
    "that are part of the show topic. "
    "Ads usually run back to back in breaks at the start, middle and end of the episode. "
    "Report every ad in a break as its own entry, even when several different sponsors follow each other. "
    "Each entry must cover the whole ad: startMs is the start of its first transcript line "
    "(such as \"is sponsored by\") and endMs is the end of its last line, including the call to action, "
    "URL and legal disclaimer, right before the next ad or the show resumes. "
    "Return ONLY valid JSON with the shape: "
    '{"skips": [{"startMs": 12000, "endMs": 68000, "label": "sponsor", "summary": "Short brand or ad note"}]}. '
    'Valid labels are "sponsor", "ad", "promo", "intro", "outro". '
    "If there are no skippable ad/sponsor segments, return {\"skips\": []}."
)

TIMESTAMP_RE = re.compile(r"^(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?$")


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
        parts.append("RssTranscript (reference from feed; may omit dynamic ads):\n" + rss_transcript.strip()[:40000])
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


def sanitize_skips(raw_skips: List[Dict[str, Any]], duration_ms: int, min_duration_ms: int = 5000) -> List[SkipSegment]:
    parsed: List[SkipSegment] = []
    for item in raw_skips:
        if not isinstance(item, dict):
            continue
        start_ms = parse_timestamp_value(item.get("startMs", item.get("start_ms", item.get("start"))))
        end_ms = parse_timestamp_value(item.get("endMs", item.get("end_ms", item.get("end"))))
        if start_ms is None or end_ms is None:
            continue
        start_ms = max(0, start_ms)
        if duration_ms > 0:
            end_ms = min(duration_ms, end_ms)
        if end_ms - start_ms < min_duration_ms:
            continue
        label = str(item.get("label", "ad")).strip().lower() or "ad"
        summary = str(item.get("summary", "")).strip()[:120]
        parsed.append(SkipSegment(start_ms=start_ms, end_ms=end_ms, label=label, summary=summary))

    parsed.sort(key=lambda s: s.start_ms)
    merged: List[SkipSegment] = []
    for seg in parsed:
        if merged and seg.start_ms <= merged[-1].end_ms + 5000:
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
    inferred_duration = duration_ms if duration_ms > 0 else max(seg.end_ms for seg in whisper_segments)
    return sanitize_skips(raw_skips, inferred_duration)
