"""Application configuration settings for PayLite AI Assistant."""

from functools import lru_cache
import os
from pathlib import Path
from typing import Any, Literal
from urllib.parse import urlparse
from urllib.request import url2pathname

from pydantic import Field, PrivateAttr, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

BASE_DIR = Path(__file__).resolve().parents[2]


class Settings(BaseSettings):
    """Centralized application settings loaded from environment variables."""

    _explicit_init_fields: frozenset[str] = PrivateAttr(default_factory=frozenset)

    def __init__(self, **data: Any) -> None:
        super().__init__(**data)
        self._explicit_init_fields = frozenset(data.keys())

    model_config = SettingsConfigDict(
        env_file=str(BASE_DIR / ".env"),
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_name: str = Field(default="PayLite AI Assistant")
    app_env: str = Field(default="development")
    paylite_jwt_public_key_location: str = ""
    paylite_jwt_issuer: str = "paylite-merchant-access"
    paylite_jwt_audience: str = "paylite-api"
    debug: bool = Field(default=True)
    host: str = Field(default="127.0.0.1")
    port: int = Field(default=8000)

    # Embedding configuration
    embedding_model: str = Field(default="BAAI/bge-base-en-v1.5")
    embedding_batch_size: int = Field(default=32, ge=1)
    query_instruction: str = Field(
        default="Represent this sentence for searching relevant passages: "
    )

    # Chunking configuration
    chunk_size: int = Field(default=800, ge=1)
    chunk_overlap: int = Field(default=150, ge=0)

    # Vector store & indexing configuration
    chroma_persist_dir: Path = Field(default=Path("vector_db/chroma"))
    chroma_collection: str = Field(default="paylite_policies")
    faiss_index_dir: Path = Field(default=Path("faiss_index"))
    policy_document_dir: Path = Field(default=Path("data/policies"))

    # Retrieval & reranking configuration
    top_k: int = Field(default=10, ge=1)
    rerank_top_k: int = Field(default=5, ge=1)
    min_similarity_score: float | None = Field(default=None)
    min_rerank_score: float | None = Field(default=None)
    reranker_model: str = Field(default="cross-encoder/ms-marco-MiniLM-L-6-v2")
    reranker_local_files_only: bool = Field(default=True)

    # Context configuration
    max_context_chunks: int = Field(default=5, ge=1)
    max_context_characters: int | None = Field(default=None, ge=1)

    # Ollama LLM configuration
    ollama_base_url: str = Field(default="http://localhost:11434")
    ollama_model: str = Field(default="qwen3:4b")
    ollama_timeout: float = Field(default=120.0, gt=0.0)
    ollama_num_ctx: int = Field(default=4096, ge=512)
    ollama_keep_alive: str = Field(default="10m")

    # MCP Client & AI Agent configuration
    mcp_transport: Literal["in_memory", "stdio", "streamable-http"] = Field(
        default="in_memory"
    )
    mcp_server_command: str = Field(default="")
    mcp_server_url: str = Field(default="http://127.0.0.1:8000/mcp/")
    mcp_timeout: float = Field(default=30.0, gt=0.0)
    chat_history_limit: int = Field(default=20, ge=1)
    agent_max_tool_calls: int = Field(default=5, ge=1)
    agent_max_history_messages: int = Field(default=8, ge=0)
    rag_cache_size: int = Field(default=64, ge=0)

    # JWT Authentication (Module 1 Merchant Access integration)
    jwt_public_key_path: Path | None = Field(default=None)
    jwt_public_key: str | None = Field(default=None, repr=False)
    jwt_algorithm: Literal["RS256"] = Field(default="RS256")
    jwt_issuer: str = Field(default="paylite-merchant-access")
    jwt_audience: str = Field(default="paylite-api")
    require_jwt_on_startup: bool = Field(default=False)

    # Backend client selection & module URLs
    payment_backend: Literal["mock", "rest"] = Field(default="mock")
    ledger_backend: Literal["mock", "rest"] = Field(default="mock")
    invoice_backend: Literal["mock", "rest"] = Field(default="mock")
    mock_data_dir: Path = Field(default=Path("../tools"))
    use_mock_backend: bool = Field(default=True)
    mock_backend_path: Path = Field(default=Path("../tools"))
    payments_api_url: str = Field(default="http://localhost:8082")
    ledger_api_url: str = Field(default="http://localhost:8083")
    invoices_api_url: str = Field(default="http://localhost:8086")
    backend_api_timeout: float = Field(default=10.0, gt=0.0)

    @field_validator(
        "min_similarity_score",
        "min_rerank_score",
        "max_context_characters",
        "jwt_public_key_path",
        "jwt_public_key",
        mode="before",
    )
    @classmethod
    def _empty_string_to_none(cls, value: Any) -> Any:
        """Convert blank environment variable strings into None for optional fields."""
        if isinstance(value, str):
            stripped = value.strip()
            if not stripped:
                return None
            return stripped
        return value

    @field_validator("jwt_public_key_path", mode="before")
    @classmethod
    def _normalize_public_key_location(cls, value: Any) -> Any:
        """Accept local file paths as well as Module 1 `file://` URIs."""
        if value is None:
            return None
        if isinstance(value, Path):
            return value
        raw = str(value).strip().strip("\"'")
        if not raw:
            return None
        if raw.lower().startswith("file:"):
            parsed = urlparse(raw)
            uri_path = url2pathname(parsed.path or raw[5:])
            return Path(uri_path)
        return Path(raw)

    @field_validator("jwt_issuer", "jwt_audience", mode="before")
    @classmethod
    def _validate_non_blank_jwt_setting(cls, value: Any) -> Any:
        """Ensure JWT issuer and audience settings are non-empty strings."""
        if not isinstance(value, str) or not value.strip():
            raise ValueError("JWT issuer and audience must be non-empty strings.")
        return value.strip()

    @model_validator(mode="after")
    def validate_bounds(self) -> "Settings":
        """Validate chunking and retrieval bounds."""
        if self.chunk_overlap >= self.chunk_size:
            raise ValueError(
                f"chunk_overlap ({self.chunk_overlap}) must be less than chunk_size ({self.chunk_size})."
            )
        if self.rerank_top_k > self.top_k:
            raise ValueError(
                f"rerank_top_k ({self.rerank_top_k}) cannot exceed top_k ({self.top_k})."
            )
        return self

    def resolve_path(self, path: Path) -> Path:
        """Resolve a relative path against the ai-assistant project root."""
        return path if path.is_absolute() else (BASE_DIR / path).resolve()

    @property
    def resolved_chroma_persist_dir(self) -> Path:
        """Absolute path to ChromaDB persistence directory."""
        return self.resolve_path(self.chroma_persist_dir)

    @property
    def resolved_faiss_index_dir(self) -> Path:
        """Absolute path to FAISS index persistence directory."""
        return self.resolve_path(self.faiss_index_dir)

    @property
    def resolved_policy_document_dir(self) -> Path:
        """Absolute path to policy documents directory."""
        return self.resolve_path(self.policy_document_dir)

    @property
    def resolved_mock_data_dir(self) -> Path:
        """Absolute path to root mock JSON data directory."""
        configured = self.mock_data_dir or self.mock_backend_path
        return self.resolve_path(configured)

    @property
    def resolved_jwt_public_key_path(self) -> Path | None:
        """Absolute path to Module 1's SPKI RSA public PEM file, if configured."""
        alias_explicit = (
            "paylite_jwt_public_key_location" in self._explicit_init_fields
            and "jwt_public_key_path" not in self._explicit_init_fields
        )
        if alias_explicit:
            alias = self.paylite_jwt_public_key_location.strip()
            return self.resolve_path(self._normalize_public_key_location(alias)) if alias else None

        configured = self.jwt_public_key_path
        if configured is None:
            alias = (
                self.paylite_jwt_public_key_location
                or os.getenv("PAYLITE_JWT_PUBLIC_KEY_LOCATION", "")
            ).strip()
            if alias:
                configured = self._normalize_public_key_location(alias)
        if configured is None:
            return None
        return self.resolve_path(configured)

    @property
    def resolved_jwt_issuer(self) -> str:
        """Return effective JWT issuer (`JWT_ISSUER`, falling back to `PAYLITE_JWT_ISSUER`)."""
        if self.jwt_issuer != "paylite-merchant-access":
            return self.jwt_issuer
        return self.paylite_jwt_issuer.strip() or self.jwt_issuer

    @property
    def resolved_jwt_audience(self) -> str:
        """Return effective JWT audience (`JWT_AUDIENCE`, falling back to `PAYLITE_JWT_AUDIENCE`)."""
        if self.jwt_audience != "paylite-api":
            return self.jwt_audience
        return self.paylite_jwt_audience.strip() or self.jwt_audience

    @property
    def normalized_jwt_public_key_pem(self) -> str | None:
        """Return inline PEM string with escaped newlines normalized, if configured."""
        if not self.jwt_public_key:
            return None
        pem = self.jwt_public_key.strip().strip("\"'")
        if "\\n" in pem:
            pem = pem.replace("\\r\\n", "\n").replace("\\n", "\n")
        return pem or None


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    """Return cached application settings instance."""
    return Settings()
