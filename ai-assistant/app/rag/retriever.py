"""FAISS dense vector retrieval backed by persistent ChromaDB chunk lookup."""

import logging
from typing import Sequence

import numpy as np

from app.rag.models import FileType
from app.rag.schemas.retrieval import FaissSearchHit, RetrievedChunk
from app.rag.vector_store import ChromaVectorStore, FaissIndexStore, VectorStoreError

logger = logging.getLogger(__name__)


class RetrievalError(Exception):
    """Raised when dense retrieval or ChromaDB chunk lookup encounters a fatal error."""


class FaissDenseRetriever:
    """Retrieves Top-K semantically similar chunks from FAISS and hydrates them from ChromaDB."""

    def __init__(
        self,
        faiss_store: FaissIndexStore,
        chroma_store: ChromaVectorStore,
        top_k: int = 10,
        min_similarity_score: float | None = None,
        auto_load: bool = True,
    ) -> None:
        if top_k <= 0:
            raise ValueError(f"top_k must be positive, got {top_k}.")
        self.faiss_store = faiss_store
        self.chroma_store = chroma_store
        self.top_k = top_k
        self.min_similarity_score = min_similarity_score
        self._index_loaded = False

        if auto_load:
            self.load_index()

    def load_index(self) -> bool:
        """Load the persisted FAISS index and chunk ID mapping once."""
        try:
            loaded = self.faiss_store.load()
        except VectorStoreError as exc:
            raise RetrievalError(f"Failed to load FAISS index: {exc}") from exc

        self._index_loaded = loaded
        if not loaded:
            logger.warning(
                "Persisted FAISS index not found at '%s'. Retrieval will return empty results.",
                self.faiss_store.index_dir,
            )
        else:
            logger.info(
                "Loaded FAISS index (%d vectors, dim=%d) for dense retrieval.",
                self.faiss_store.count(),
                self.faiss_store.dimension,
            )
        return loaded

    def search_faiss(
        self,
        query_embedding: np.ndarray,
        top_k: int | None = None,
        min_similarity_score: float | None = None,
    ) -> list[FaissSearchHit]:
        """Search FAISS `IndexFlatIP` with a normalized query vector and return mapped hits."""
        k = top_k if top_k is not None else self.top_k
        if k <= 0:
            raise ValueError(f"top_k must be positive, got {k}.")

        if not self._index_loaded or self.faiss_store.index is None:
            logger.warning("FAISS index is unavailable or not loaded.")
            return []

        total_vectors = self.faiss_store.count()
        if total_vectors == 0:
            logger.warning("FAISS index is empty (0 vectors).")
            return []

        vec = np.asarray(query_embedding, dtype=np.float32)
        if vec.ndim == 1:
            vec = vec.reshape(1, -1)
        if vec.ndim != 2 or vec.shape[0] != 1:
            raise RetrievalError(
                f"Expected query embedding of shape (1, dim), got {vec.shape}."
            )
        if vec.shape[1] != self.faiss_store.dimension:
            raise RetrievalError(
                f"Query vector dimension ({vec.shape[1]}) does not match "
                f"FAISS index dimension ({self.faiss_store.dimension})."
            )
        if np.isnan(vec).any() or np.isinf(vec).any():
            raise RetrievalError("Query vector contains NaN or infinite values.")

        effective_k = min(k, total_vectors)
        scores, indices = self.faiss_store.index.search(
            np.ascontiguousarray(vec, dtype=np.float32),
            effective_k,
        )

        threshold = (
            min_similarity_score
            if min_similarity_score is not None
            else self.min_similarity_score
        )
        hits: list[FaissSearchHit] = []
        seen_ids: set[str] = set()

        for raw_score, raw_pos in zip(scores[0], indices[0]):
            pos = int(raw_pos)
            if pos < 0:
                continue
            if pos >= len(self.faiss_store.chunk_ids):
                logger.warning("Ignoring out-of-range FAISS index position %d.", pos)
                continue

            chunk_id = self.faiss_store.get_chunk_id(pos)
            if not chunk_id or chunk_id in seen_ids:
                continue

            score = float(raw_score)
            if threshold is not None and score < threshold:
                continue

            seen_ids.add(chunk_id)
            hits.append(FaissSearchHit(chunk_id=chunk_id, retrieval_score=score))

        return hits

    def fetch_chunks(self, hits: Sequence[FaissSearchHit]) -> list[RetrievedChunk]:
        """Hydrate FAISS hits with chunk text and metadata from ChromaDB."""
        if not hits:
            return []

        chunk_ids = [hit.chunk_id for hit in hits]
        records = self.chroma_store.get_by_ids(chunk_ids)
        records_by_id = {record["chunk_id"]: record for record in records}

        retrieved: list[RetrievedChunk] = []
        for hit in hits:
            record = records_by_id.get(hit.chunk_id)
            if record is None:
                logger.warning(
                    "Chunk ID '%s' mapped by FAISS was not found in ChromaDB; skipping.",
                    hit.chunk_id,
                )
                continue

            metadata = record.get("metadata") or {}
            text = record.get("text") or ""
            if not text.strip():
                logger.warning(
                    "Chunk ID '%s' in ChromaDB has empty text; skipping.",
                    hit.chunk_id,
                )
                continue

            raw_page = metadata.get("page_number")
            page_number = int(raw_page) if raw_page is not None else None
            raw_file_type = str(metadata.get("file_type", FileType.TEXT.value))
            try:
                file_type = FileType(raw_file_type)
            except ValueError:
                file_type = FileType.TEXT

            retrieved.append(
                RetrievedChunk(
                    chunk_id=hit.chunk_id,
                    document_id=str(metadata.get("document_id", "")),
                    source=str(metadata.get("source", "unknown")),
                    file_type=file_type,
                    page_number=page_number,
                    chunk_index=int(metadata.get("chunk_index", 0)),
                    text=text,
                    retrieval_score=hit.retrieval_score,
                )
            )

        return retrieved

    def retrieve(
        self,
        query_embedding: np.ndarray,
        top_k: int | None = None,
        min_similarity_score: float | None = None,
    ) -> list[RetrievedChunk]:
        """Run FAISS dense search followed by ChromaDB chunk lookup."""
        hits = self.search_faiss(
            query_embedding,
            top_k=top_k,
            min_similarity_score=min_similarity_score,
        )
        return self.fetch_chunks(hits)
