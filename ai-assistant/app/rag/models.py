"""Pydantic domain models for the PayLite RAG indexing pipeline."""

from enum import Enum
from typing import Any

from pydantic import BaseModel, Field


class FileType(str, Enum):
    """Supported document file formats."""

    PDF = "pdf"
    MARKDOWN = "markdown"
    TEXT = "txt"


class LoadedPage(BaseModel):
    """Represents a single extracted page or text unit from a document."""

    text: str
    page_number: int | None = Field(default=None, ge=1)


class LoadedDocument(BaseModel):
    """Standardized document representation independent of source file format."""

    document_id: str
    source: str
    source_path: str
    file_type: FileType
    file_hash: str
    document_version: str = "1.0"
    pages: list[LoadedPage] = Field(default_factory=list)


class ChunkMetadata(BaseModel):
    """Structured metadata attached to each indexed document chunk."""

    chunk_id: str
    document_id: str
    source: str
    file_type: FileType
    page_number: int | None = Field(default=None, ge=1)
    page_start: int | None = Field(default=None, ge=1)
    page_end: int | None = Field(default=None, ge=1)
    chunk_index: int = Field(ge=0)
    total_chunks: int = Field(ge=1)
    file_hash: str
    ingested_at: str
    document_version: str = "1.0"
    char_count: int = Field(ge=1)

    def to_chroma_metadata(self) -> dict[str, str | int | float | bool]:
        """Serialize metadata using only ChromaDB-supported scalar types.

        Excludes `None` values (e.g., `page_number` for Markdown/TXT files) and
        omits chunk text because ChromaDB stores text in its `documents` field.
        """
        data: dict[str, str | int | float | bool] = {
            "chunk_id": self.chunk_id,
            "document_id": self.document_id,
            "source": self.source,
            "file_type": self.file_type.value,
            "chunk_index": self.chunk_index,
            "total_chunks": self.total_chunks,
            "file_hash": self.file_hash,
            "ingested_at": self.ingested_at,
            "document_version": self.document_version,
            "char_count": self.char_count,
        }
        if self.page_number is not None:
            data["page_number"] = self.page_number
        if self.page_start is not None:
            data["page_start"] = self.page_start
        if self.page_end is not None:
            data["page_end"] = self.page_end
        return data

    @classmethod
    def from_chroma_metadata(
        cls,
        chunk_id: str,
        metadata: dict[str, Any],
    ) -> "ChunkMetadata":
        """Reconstruct a `ChunkMetadata` object from stored ChromaDB metadata."""
        page_number = (
            int(metadata["page_number"])
            if metadata.get("page_number") is not None
            else None
        )
        page_start = (
            int(metadata["page_start"])
            if metadata.get("page_start") is not None
            else page_number
        )
        page_end = (
            int(metadata["page_end"])
            if metadata.get("page_end") is not None
            else page_number
        )
        if page_number is None and page_start is not None:
            page_number = page_start

        return cls(
            chunk_id=str(metadata.get("chunk_id", chunk_id)),
            document_id=str(metadata["document_id"]),
            source=str(metadata["source"]),
            file_type=FileType(str(metadata["file_type"])),
            page_number=page_number,
            page_start=page_start,
            page_end=page_end,
            chunk_index=int(metadata["chunk_index"]),
            total_chunks=int(metadata["total_chunks"]),
            file_hash=str(metadata["file_hash"]),
            ingested_at=str(metadata["ingested_at"]),
            document_version=str(metadata.get("document_version", "1.0")),
            char_count=int(metadata["char_count"]),
        )


class TextChunk(BaseModel):
    """A split document chunk paired with its deterministic metadata."""

    chunk_id: str
    text: str
    metadata: ChunkMetadata

    def to_dict(self) -> dict[str, Any]:
        """Return a JSON-serializable dictionary including chunk text and metadata."""
        return {
            "chunk_id": self.metadata.chunk_id,
            "document_id": self.metadata.document_id,
            "source": self.metadata.source,
            "file_type": self.metadata.file_type.value,
            "page_number": self.metadata.page_number,
            "page_start": self.metadata.page_start,
            "page_end": self.metadata.page_end,
            "chunk_index": self.metadata.chunk_index,
            "total_chunks": self.metadata.total_chunks,
            "text": self.text,
            "file_hash": self.metadata.file_hash,
            "ingested_at": self.metadata.ingested_at,
            "document_version": self.metadata.document_version,
            "char_count": self.metadata.char_count,
        }


class DocumentFailure(BaseModel):
    """Represents a single document that failed during loading or indexing."""

    source: str
    source_path: str
    error_type: str
    error_message: str


class IndexingStatus(str, Enum):
    """Overall status of an indexing pipeline execution."""

    SUCCESS = "SUCCESS"
    PARTIAL_SUCCESS = "PARTIAL_SUCCESS"
    FAILED = "FAILED"
    NO_DOCUMENTS = "NO_DOCUMENTS"


class IndexingReport(BaseModel):
    """Summary statistics and failure details returned by the indexing service."""

    total_documents: int = 0
    successful_documents: int = 0
    failed_documents: int = 0
    indexed_documents: int = 0
    skipped_documents: int = 0
    deleted_documents: int = 0
    total_chunks: int = 0
    total_embeddings: int = 0
    total_stored_chunks: int = 0
    vector_dimension: int = 0
    status: IndexingStatus = IndexingStatus.NO_DOCUMENTS
    failures: list[DocumentFailure] = Field(default_factory=list)
