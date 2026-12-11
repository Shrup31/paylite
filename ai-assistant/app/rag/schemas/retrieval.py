"""Pydantic schemas for FAISS retrieval, ChromaDB lookup, and Cross-Encoder reranking."""

from pydantic import BaseModel, Field

from app.rag.models import FileType


class FaissSearchHit(BaseModel):
    """Represents a raw vector match returned by FAISS dense retrieval."""

    chunk_id: str
    retrieval_score: float


class RetrievedChunk(BaseModel):
    """Chunk record reconstructed from ChromaDB paired with its FAISS similarity score."""

    chunk_id: str
    document_id: str
    source: str
    file_type: FileType
    page_number: int | None = Field(default=None, ge=1)
    chunk_index: int = Field(ge=0)
    text: str
    retrieval_score: float


class RerankedChunk(RetrievedChunk):
    """Retrieved chunk enriched with a Cross-Encoder relevance score."""

    rerank_score: float


class BuiltContext(BaseModel):
    """Structured prompt context and source-reference mapping built from reranked chunks."""

    context_text: str
    source_map: dict[int, RerankedChunk] = Field(default_factory=dict)
    selected_chunks: list[RerankedChunk] = Field(default_factory=list)
