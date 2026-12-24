"""Configuration settings for the standalone PayLite Ragas evaluation framework."""

from __future__ import annotations

from dataclasses import dataclass
import os
from pathlib import Path
from urllib.parse import urlparse

from dotenv import load_dotenv

EVAL_ROOT = Path(__file__).resolve().parents[1]


def _parse_bool(raw: str | None, default: bool) -> bool:
    if raw is None or not raw.strip():
        return default
    normalized = raw.strip().lower()
    if normalized in {"1", "true", "yes", "on"}:
        return True
    if normalized in {"0", "false", "no", "off"}:
        return False
    raise ValueError(f"Invalid boolean configuration value: '{raw}'.")


def _parse_int(raw: str | None, default: int, *, minimum: int = 0) -> int:
    if raw is None or not raw.strip():
        return default
    try:
        value = int(raw.strip())
    except ValueError as exc:
        raise ValueError(f"Invalid integer configuration value: '{raw}'.") from exc
    if value < minimum:
        raise ValueError(f"Configuration value {value} must be >= {minimum}.")
    return value


def _parse_float(raw: str | None, default: float, *, minimum: float = 0.0) -> float:
    if raw is None or not raw.strip():
        return default
    try:
        value = float(raw.strip())
    except ValueError as exc:
        raise ValueError(f"Invalid float configuration value: '{raw}'.") from exc
    if value < minimum:
        raise ValueError(f"Configuration value {value} must be >= {minimum}.")
    return value


def _resolve_eval_path(raw: str | None, default_rel: str) -> Path:
    candidate = Path((raw or "").strip() or default_rel)
    if candidate.is_absolute():
        return candidate
    return (EVAL_ROOT / candidate).resolve()


@dataclass(frozen=True)
class EvaluationSettings:
    """Validated runtime settings for local Ragas evaluation."""

    rag_api_base_url: str
    rag_api_endpoint: str
    rag_health_endpoint: str
    ollama_base_url: str
    ollama_model: str
    ollama_timeout: float
    embedding_model: str
    embedding_local_files_only: bool
    api_timeout: float
    max_retries: int
    retry_backoff_seconds: float
    questions_file: Path
    generated_dataset_file: Path
    reports_dir: Path

    @property
    def rag_query_url(self) -> str:
        """Full URL for the PayLite RAG query endpoint."""
        endpoint = self.rag_api_endpoint if self.rag_api_endpoint.startswith("/") else f"/{self.rag_api_endpoint}"
        return f"{self.rag_api_base_url.rstrip('/')}{endpoint}"

    @property
    def rag_health_url(self) -> str:
        """Full URL for the FastAPI health check endpoint."""
        endpoint = self.rag_health_endpoint if self.rag_health_endpoint.startswith("/") else f"/{self.rag_health_endpoint}"
        return f"{self.rag_api_base_url.rstrip('/')}{endpoint}"

    @property
    def ollama_native_base_url(self) -> str:
        """Base Ollama URL without trailing `/v1` for `/api/tags` checks."""
        base = self.ollama_base_url.rstrip("/")
        if base.endswith("/v1"):
            return base[:-3].rstrip("/")
        return base

    def validate(self) -> None:
        """Validate URLs, numeric bounds, and required local settings."""
        for label, url in (
            ("RAG_API_BASE_URL", self.rag_api_base_url),
            ("OLLAMA_BASE_URL", self.ollama_base_url),
        ):
            parsed = urlparse(url)
            if parsed.scheme not in {"http", "https"} or not parsed.netloc:
                raise ValueError(f"{label} must be a valid http(s) URL, got '{url}'.")

        if not self.rag_api_endpoint.strip():
            raise ValueError("RAG_API_ENDPOINT must not be empty.")
        if not self.ollama_model.strip():
            raise ValueError("OLLAMA_MODEL must not be empty.")
        if not self.embedding_model.strip():
            raise ValueError("EMBEDDING_MODEL must not be empty.")
        if not self.questions_file.exists():
            raise FileNotFoundError(
                f"Questions file not found: '{self.questions_file}'."
            )

        # Enforce local-only Ollama check to prevent accidental paid cloud routing.
        ollama_host = (urlparse(self.ollama_base_url).hostname or "").lower()
        if ollama_host not in {"localhost", "127.0.0.1", "::1"}:
            raise ValueError(
                f"OLLAMA_BASE_URL must point to a local host, got '{self.ollama_base_url}'."
            )


def load_settings(env_file: Path | None = None) -> EvaluationSettings:
    """Load settings from `rag-evaluation/.env` (if present) and environment variables."""
    resolved_env = env_file or (EVAL_ROOT / ".env")
    if resolved_env.exists():
        load_dotenv(dotenv_path=resolved_env, override=False)

    settings = EvaluationSettings(
        rag_api_base_url=os.getenv("RAG_API_BASE_URL", "http://127.0.0.1:8000").strip().rstrip("/"),
        rag_api_endpoint=os.getenv("RAG_API_ENDPOINT", "/api/v1/rag/query").strip(),
        rag_health_endpoint=os.getenv("RAG_HEALTH_ENDPOINT", "/health").strip(),
        ollama_base_url=os.getenv("OLLAMA_BASE_URL", "http://localhost:11434/v1").strip().rstrip("/"),
        ollama_model=os.getenv("OLLAMA_MODEL", "qwen3:4b").strip(),
        ollama_timeout=_parse_float(os.getenv("OLLAMA_TIMEOUT"), 180.0, minimum=1.0),
        embedding_model=os.getenv("EMBEDDING_MODEL", "BAAI/bge-base-en-v1.5").strip(),
        embedding_local_files_only=_parse_bool(os.getenv("EMBEDDING_LOCAL_FILES_ONLY"), True),
        api_timeout=_parse_float(os.getenv("API_TIMEOUT"), 120.0, minimum=1.0),
        max_retries=_parse_int(os.getenv("MAX_RETRIES"), 2, minimum=0),
        retry_backoff_seconds=_parse_float(os.getenv("RETRY_BACKOFF_SECONDS"), 2.0, minimum=0.0),
        questions_file=_resolve_eval_path(os.getenv("QUESTIONS_FILE"), "datasets/questions.json"),
        generated_dataset_file=_resolve_eval_path(
            os.getenv("GENERATED_DATASET_FILE"),
            "datasets/generated_dataset.json",
        ),
        reports_dir=_resolve_eval_path(os.getenv("REPORTS_DIR"), "reports"),
    )
    settings.validate()
    return settings
