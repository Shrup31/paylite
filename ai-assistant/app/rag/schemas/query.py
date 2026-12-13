"""Pydantic request, response, citation, and status schemas for the RAG query API."""

from enum import Enum

from pydantic import BaseModel, Field, field_validator


class QueryStatus(str, Enum):
    """Outcome status of a RAG query execution."""

    SUCCESS = "SUCCESS"
    INSUFFICIENT_CONTEXT = "INSUFFICIENT_CONTEXT"
    ERROR = "ERROR"


class RAGQueryRequest(BaseModel):
    """Incoming merchant policy question payload."""

    question: str = Field(..., min_length=1, description="Merchant natural-language question.")

    @field_validator("question")
    @classmethod
    def _validate_non_empty_question(cls, value: str) -> str:
        if not value or not value.strip():
            raise ValueError("Question must not be empty or whitespace only.")
        return value


class Citation(BaseModel):
    """Validated policy source citation attached to an assistant answer."""

    source: str
    page_number: int | None = Field(default=None, ge=1)
    chunk_id: str
    source_reference: int = Field(ge=1)


class RetrievalSummary(BaseModel):
    """Lightweight retrieval and reranking counts exposed in the API response."""

    retrieved_chunks: int = Field(ge=0)
    reranked_chunks: int = Field(ge=0)


class RAGQueryResponse(BaseModel):
    """Structured RAG query response returned by POST /api/v1/rag/query."""

    question: str
    answer: str
    citations: list[Citation] = Field(default_factory=list)
    retrieval: RetrievalSummary
    status: QueryStatus


class LLMGeneratedAnswer(BaseModel):
    """Validated structured JSON output produced by the Ollama LLM."""

    answer: str
    cited_sources: list[int] = Field(default_factory=list)
