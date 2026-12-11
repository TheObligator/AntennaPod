from dataclasses import dataclass
from pathlib import Path
import os
import subprocess
import sys

BASE_DIR = Path(__file__).resolve().parent


def _load_dotenv_file(env_path: Path) -> None:
    if not env_path.exists():
        return
    for raw_line in env_path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip().strip('"').strip("'")
        if key and key not in os.environ:
            os.environ[key] = value


_load_dotenv_file(BASE_DIR / ".env")

KEYCHAIN_SERVICE_PREFIX = "antennapod-skip-server"
PARSER_VERSION = 2


def _read_keychain(name: str) -> str:
    if sys.platform != "darwin":
        return ""
    service = f"{KEYCHAIN_SERVICE_PREFIX}-{name}"
    result = subprocess.run(
        ["security", "find-generic-password", "-s", service, "-w"],
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode == 0:
        return result.stdout.strip()
    return ""


def resolve_secret(env_name: str, keychain_name: str, use_keychain: bool) -> str:
    value = os.getenv(env_name, "").strip()
    if value:
        return value
    if use_keychain:
        return _read_keychain(keychain_name)
    return ""


@dataclass(frozen=True)
class Settings:
    host: str
    port: int
    llm_provider: str
    openai_model: str
    gemini_model: str
    whisper_model: str
    use_keychain: bool
    job_ttl_seconds: int
    max_upload_bytes: int
    work_dir: Path
    server_token: str
    openai_api_key: str
    gemini_api_key: str
    openai_reasoning_effort: str = "low"
    parser_version: int = PARSER_VERSION

    @property
    def active_model(self) -> str:
        if self.llm_provider == "gemini":
            return self.gemini_model
        return self.openai_model

    @property
    def active_api_key(self) -> str:
        if self.llm_provider == "gemini":
            return self.gemini_api_key
        return self.openai_api_key


def load_settings() -> Settings:
    use_keychain = os.getenv("USE_KEYCHAIN", "true").strip().lower() in ("1", "true", "yes")
    provider = os.getenv("LLM_PROVIDER", "openai").strip().lower()
    if provider not in ("openai", "gemini"):
        raise ValueError(f"Unsupported LLM_PROVIDER: {provider}")
    work_dir = Path(os.getenv("WORK_DIR", str(BASE_DIR / "work")))
    work_dir.mkdir(parents=True, exist_ok=True)
    return Settings(
        host=os.getenv("HOST", "127.0.0.1"),
        port=int(os.getenv("PORT", "8788")),
        llm_provider=provider,
        openai_model=os.getenv("OPENAI_MODEL", "gpt-6-luna"),
        gemini_model=os.getenv("GEMINI_MODEL", "gemini-2.5-flash-lite"),
        whisper_model=os.getenv("WHISPER_MODEL", "mlx-community/whisper-large-v3-turbo"),
        use_keychain=use_keychain,
        job_ttl_seconds=int(os.getenv("JOB_TTL_SECONDS", "3600")),
        max_upload_bytes=int(os.getenv("MAX_UPLOAD_BYTES", "524288000")),
        work_dir=work_dir,
        server_token=resolve_secret("SKIP_SERVER_TOKEN", "bearer-token", use_keychain),
        openai_api_key=resolve_secret("OPENAI_API_KEY", "openai-api-key", use_keychain),
        gemini_api_key=resolve_secret("GEMINI_API_KEY", "gemini-api-key", use_keychain),
        openai_reasoning_effort=os.getenv("OPENAI_REASONING_EFFORT", "low").strip(),
        parser_version=int(os.getenv("PARSER_VERSION", str(PARSER_VERSION))),
    )
