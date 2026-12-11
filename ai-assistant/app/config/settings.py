"""Application configuration settings for PayLite AI Assistant."""

from functools import lru_cache
from pathlib import Path

from pydantic import Field, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

BASE_DIR = Path(__file__).resolve().parents[2]


class Settings(BaseSettings):
    """Centralized application settings loaded from environment variables."""

    model_config = SettingsConfigDict(
        env_file=str(BASE_DIR / ".env"),
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_name: str = Field(default="PayLite AI Assistant")
    app_env: str = Field(default="development")
    debug: bool = Field(default=True)
    host: str = Field(default="127.0.0.1")
    port: int = Field(default=8000)

    # Embedding configuration
    embedding_model: str = Field(default="BAAI/bge-base-en-v1.5")
    embedding_batch_size: int = Field(default=32, ge=1)

    # Chunking configuration
    chunk_size: int = Field(default=800, ge=1)
    chunk_overlap: int = Field(default=150, ge=0)

    # Vector store & indexing configuration
    chroma_persist_dir: Path = Field(default=Path("vector_db/chroma"))
    chroma_collection: str = Field(default="paylite_policies")
    faiss_index_dir: Path = Field(default=Path("faiss_index"))
    policy_document_dir: Path = Field(default=Path("data/policies"))

    @model_validator(mode="after")
    def validate_chunking_bounds(self) -> "Settings":
        """Ensure chunk overlap is strictly smaller than chunk size."""
        if self.chunk_overlap >= self.chunk_size:
            raise ValueError(
                f"chunk_overlap ({self.chunk_overlap}) must be less than chunk_size ({self.chunk_size})."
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


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    """Return cached application settings instance."""
    return Settings()
