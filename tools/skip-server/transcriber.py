from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, List
import json
import subprocess
import sys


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
    hours = clamped // 3600000
    minutes = (clamped % 3600000) // 60000
    seconds = (clamped % 60000) // 1000
    if hours > 0:
        return f"{hours:02d}:{minutes:02d}:{seconds:02d}"
    return f"{minutes:02d}:{seconds:02d}"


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


def _run_worker(audio_path: str, model_name: str) -> None:
    import mlx_whisper

    output: Dict[str, Any] = mlx_whisper.transcribe(audio_path, path_or_hf_repo=model_name)
    raw_segments = output.get("segments", [])
    compact = [
        {
            "start": float(seg.get("start", 0.0)),
            "end": float(seg.get("end", 0.0)),
            "text": str(seg.get("text", "")).strip(),
        }
        for seg in raw_segments
    ]
    sys.stdout.write(json.dumps(compact))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.stderr.write("Usage: python transcriber.py <audio_path> <model_name>\n")
        sys.exit(2)
    _run_worker(sys.argv[1], sys.argv[2])
