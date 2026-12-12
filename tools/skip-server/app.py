from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple
import hmac
import itertools
import logging
import queue
import threading
import time
import uuid

from fastapi import Depends, FastAPI, Header, HTTPException, Request, status
from pydantic import BaseModel, Field
from starlette.requests import ClientDisconnect

from config import Settings, load_settings
from llm import SkipSegment, detect_skips
from transcriber import Segment, _format_prompt_timestamp, segments_to_vtt, transcribe_in_subprocess

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
logger = logging.getLogger("skip-server")


class CreateJobRequest(BaseModel):
    feedTitle: str = ""
    episodeTitle: str = ""
    description: str = ""
    durationMs: int = 0
    rssTranscript: Optional[str] = None
    filename: str = Field(default="episode.mp3", max_length=255)
    priority: bool = False
    episodeKey: Optional[str] = Field(default=None, max_length=512)
    force: bool = False


@dataclass
class JobRecord:
    job_id: str
    audio_path: Path
    feed_title: str
    episode_title: str
    description: str
    duration_ms: int
    rss_transcript: Optional[str]
    priority: bool = False
    episode_key: Optional[str] = None
    status: str = "uploading"
    bytes_received: int = 0
    created_at: float = field(default_factory=time.time)
    updated_at: float = field(default_factory=time.time)
    skips: List[Dict[str, Any]] = field(default_factory=list)
    transcript_vtt: Optional[str] = None
    parser_version: int = 0
    error: Optional[str] = None


class SkipServerState:
    def __init__(
        self,
        settings: Settings,
        transcribe_fn: Callable[[Path, str], List[Segment]] = transcribe_in_subprocess,
        detect_fn: Callable[..., List[SkipSegment]] = detect_skips,
    ) -> None:
        self.settings = settings
        self.transcribe_fn = transcribe_fn
        self.detect_fn = detect_fn
        self.jobs: Dict[str, JobRecord] = {}
        self.lock = threading.Lock()
        self._queue_seq = itertools.count()
        self.job_queue: "queue.PriorityQueue[Tuple[int, int, str]]" = queue.PriorityQueue()
        self._stop_event = threading.Event()
        self._worker = threading.Thread(target=self._worker_loop, daemon=True)
        self._worker.start()

    def stop(self) -> None:
        self._stop_event.set()
        self.job_queue.put((-1, -1, ""))
        self._worker.join(timeout=5.0)

    def enqueue_job(self, job_id: str, priority: bool) -> None:
        rank = 0 if priority else 1
        self.job_queue.put((rank, next(self._queue_seq), job_id))

    def cleanup_expired_jobs(self) -> None:
        now = time.time()
        with self.lock:
            expired_ids = [
                job_id
                for job_id, job in self.jobs.items()
                if job.status in ("done", "error", "uploading")
                and (now - job.updated_at) > self.settings.job_ttl_seconds
            ]
            for job_id in expired_ids:
                job = self.jobs.pop(job_id)
                self._remove_audio(job.audio_path)

    def _remove_audio(self, path: Path) -> None:
        try:
            if path.exists():
                path.unlink()
        except OSError:
            logger.warning("Failed to delete temp audio file: %s", path)

    def _worker_loop(self) -> None:
        while not self._stop_event.is_set():
            _, _, job_id = self.job_queue.get()
            if not job_id or self._stop_event.is_set():
                continue
            with self.lock:
                job = self.jobs.get(job_id)
                if job is None or job.status != "queued":
                    continue
                job.status = "processing"
                job.updated_at = time.time()

            try:
                logger.info("Processing job %s (%s)", job.job_id, job.episode_title)
                segments = self.transcribe_fn(job.audio_path, self.settings.whisper_model)
                self._remove_audio(job.audio_path)
                skips = self.detect_fn(
                    self.settings,
                    job.feed_title,
                    job.episode_title,
                    job.description,
                    job.duration_ms,
                    segments,
                    job.rss_transcript,
                )
                transcript_vtt = segments_to_vtt(segments) if segments else None
                with self.lock:
                    job.skips = [skip.to_dict() for skip in skips]
                    job.transcript_vtt = transcript_vtt
                    job.parser_version = self.settings.parser_version
                    job.status = "done"
                    job.updated_at = time.time()
                logger.info("Finished job %s (%s): found %d skip segments", job.job_id, job.episode_title, len(skips))
                for idx, skip in enumerate(skips, start=1):
                    logger.info(
                        "  [%d] %s-%s (%s): %s",
                        idx,
                        _format_prompt_timestamp(skip.start_ms),
                        _format_prompt_timestamp(skip.end_ms),
                        skip.label,
                        skip.summary,
                    )
            except Exception as exc:
                self._remove_audio(job.audio_path)
                logger.exception("Job %s failed", job.job_id)
                with self.lock:
                    job.status = "error"
                    job.error = str(exc)
                    job.updated_at = time.time()


def create_app(
    settings: Optional[Settings] = None,
    transcribe_fn: Callable[[Path, str], List[Segment]] = transcribe_in_subprocess,
    detect_fn: Callable[..., List[SkipSegment]] = detect_skips,
) -> FastAPI:
    resolved_settings = settings or load_settings()
    state = SkipServerState(resolved_settings, transcribe_fn=transcribe_fn, detect_fn=detect_fn)
    app = FastAPI(title="AntennaPod Skip Server")
    app.state.skip_state = state

    def verify_auth(authorization: Optional[str] = Header(default=None)) -> None:
        expected = resolved_settings.server_token
        if not expected:
            return
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Missing bearer token")
        provided = authorization[len("Bearer "):].strip()
        if not hmac.compare_digest(provided, expected):
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid bearer token")

    @app.get("/health", dependencies=[Depends(verify_auth)])
    def health() -> Dict[str, Any]:
        state.cleanup_expired_jobs()
        return {
            "status": "ok",
            "provider": resolved_settings.llm_provider,
            "model": resolved_settings.active_model,
            "whisperModel": resolved_settings.whisper_model,
            "queueDepth": state.job_queue.qsize(),
            "parserVersion": resolved_settings.parser_version,
        }

    @app.post("/jobs", dependencies=[Depends(verify_auth)])
    def create_job(payload: CreateJobRequest) -> Dict[str, Any]:
        state.cleanup_expired_jobs()
        episode_key = (payload.episodeKey or "").strip() or None
        if episode_key and not payload.force:
            promote_id = None
            with state.lock:
                for existing in state.jobs.values():
                    if existing.episode_key == episode_key and existing.status in ("queued", "processing", "done"):
                        if payload.priority and existing.status == "queued" and not existing.priority:
                            existing.priority = True
                            promote_id = existing.job_id
                        existing_id = existing.job_id
                        existing_status = existing.status
                        break
                else:
                    existing_id = None
                    existing_status = None
            if promote_id:
                state.enqueue_job(promote_id, True)
            if existing_id:
                return {"jobId": existing_id, "alreadyUploaded": True, "status": existing_status}
        job_id = uuid.uuid4().hex
        suffix = Path(payload.filename).suffix or ".mp3"
        if len(suffix) > 10 or not suffix.replace(".", "").isalnum():
            suffix = ".mp3"
        audio_path = resolved_settings.work_dir / f"{job_id}{suffix}"
        audio_path.write_bytes(b"")
        job = JobRecord(
            job_id=job_id,
            audio_path=audio_path,
            feed_title=payload.feedTitle,
            episode_title=payload.episodeTitle,
            description=payload.description,
            duration_ms=payload.durationMs,
            rss_transcript=payload.rssTranscript,
            priority=payload.priority,
            episode_key=episode_key,
        )
        with state.lock:
            state.jobs[job_id] = job
        return {"jobId": job_id, "alreadyUploaded": False}

    @app.put("/jobs/{job_id}/chunk", dependencies=[Depends(verify_auth)])
    async def upload_chunk(job_id: str, request: Request) -> Dict[str, Any]:
        with state.lock:
            job = state.jobs.get(job_id)
            if job is None:
                raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Job not found")
            if job.status != "uploading":
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Job is not accepting chunks")
        try:
            body = await request.body()
        except ClientDisconnect:
            logger.warning("Client disconnected during chunk upload for job %s", job_id)
            with state.lock:
                abandoned = state.jobs.pop(job_id, None)
            if abandoned is not None:
                state._remove_audio(abandoned.audio_path)
            raise HTTPException(status_code=499, detail="Client disconnected")
        with state.lock:
            if job.bytes_received + len(body) > resolved_settings.max_upload_bytes:
                raise HTTPException(
                    status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
                    detail="Upload exceeds max size",
                )
            with job.audio_path.open("ab") as handle:
                handle.write(body)
            job.bytes_received += len(body)
            job.updated_at = time.time()
            total = job.bytes_received
        return {"jobId": job_id, "bytesReceived": total}

    @app.post("/jobs/{job_id}/finalize", dependencies=[Depends(verify_auth)])
    def finalize_job(job_id: str) -> Dict[str, Any]:
        with state.lock:
            job = state.jobs.get(job_id)
            if job is None:
                raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Job not found")
            if job.status != "uploading":
                return {"jobId": job_id, "status": job.status}
            if job.bytes_received == 0:
                raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="No audio uploaded")
            job.status = "queued"
            job.updated_at = time.time()
            is_priority = job.priority
        state.enqueue_job(job_id, is_priority)
        return {"jobId": job_id, "status": "queued"}

    @app.get("/jobs/{job_id}", dependencies=[Depends(verify_auth)])
    def get_job(job_id: str) -> Dict[str, Any]:
        with state.lock:
            job = state.jobs.get(job_id)
            if job is None:
                raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Job not found")
            return {
                "jobId": job.job_id,
                "status": job.status,
                "skips": job.skips,
                "transcriptVtt": job.transcript_vtt,
                "parserVersion": job.parser_version or resolved_settings.parser_version,
                "error": job.error,
            }

    return app


if __name__ == "__main__":
    import uvicorn

    cfg = load_settings()
    uvicorn.run(create_app(cfg), host=cfg.host, port=cfg.port)
