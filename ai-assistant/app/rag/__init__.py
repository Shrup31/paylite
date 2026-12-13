"""RAG indexing and query pipeline components for PayLite AI Assistant."""

from app.rag.citation_handler import CitationHandler
from app.rag.context_builder import ContextBuilder
from app.rag.document_loader import (
    CorruptedDocumentError,
    DocumentLoadError,
    DocumentLoader,
    EmptyDocumentError,
    UnsupportedFileFormatError,
)
from app.rag.embeddings import EmbeddingGenerator, EmbeddingValidationError
from app.rag.indexer import IndexingService
from app.rag.models import (
    ChunkMetadata,
    DocumentFailure,
    FileType,
    IndexingReport,
    IndexingStatus,
    LoadedDocument,
    LoadedPage,
    TextChunk,
)
from app.rag.preprocessor import TextPreprocessor
from app.rag.query_processor import QueryProcessor, QueryValidationError
from app.rag.query_service import INSUFFICIENT_CONTEXT_ANSWER, QueryService
from app.rag.reranker import CrossEncoderReranker, RerankerError
from app.rag.retriever import FaissDenseRetriever, RetrievalError
from app.rag.schemas import (
    BuiltContext,
    Citation,
    FaissSearchHit,
    LLMGeneratedAnswer,
    QueryStatus,
    RAGQueryRequest,
    RAGQueryResponse,
    RerankedChunk,
    RetrievalSummary,
    RetrievedChunk,
)
from app.rag.text_splitter import RecursiveTextSplitter
from app.rag.vector_store import ChromaVectorStore, FaissIndexStore, VectorStoreError

__all__ = [
    "BuiltContext",
    "ChromaVectorStore",
    "ChunkMetadata",
    "Citation",
    "CitationHandler",
    "ContextBuilder",
    "CorruptedDocumentError",
    "CrossEncoderReranker",
    "DocumentFailure",
    "DocumentLoadError",
    "DocumentLoader",
    "EmbeddingGenerator",
    "EmbeddingValidationError",
    "EmptyDocumentError",
    "FaissDenseRetriever",
    "FaissIndexStore",
    "FaissSearchHit",
    "FileType",
    "INSUFFICIENT_CONTEXT_ANSWER",
    "IndexingReport",
    "IndexingService",
    "IndexingStatus",
    "LLMGeneratedAnswer",
    "LoadedDocument",
    "LoadedPage",
    "QueryProcessor",
    "QueryService",
    "QueryStatus",
    "QueryValidationError",
    "RAGQueryRequest",
    "RAGQueryResponse",
    "RecursiveTextSplitter",
    "RerankedChunk",
    "RerankerError",
    "RetrievalError",
    "RetrievalSummary",
    "RetrievedChunk",
    "TextChunk",
    "TextPreprocessor",
    "UnsupportedFileFormatError",
    "VectorStoreError",
]
