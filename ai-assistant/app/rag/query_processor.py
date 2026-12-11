"""Query validation, normalization, and dense embedding generation."""

import logging
import re

import numpy as np

from app.rag.embeddings import EmbeddingGenerator, EmbeddingValidationError

logger = logging.getLogger(__name__)

_WHITESPACE_RE = re.compile(r"\s+")


class QueryValidationError(ValueError):
    """Raised when a user query is empty or invalid."""


class QueryProcessor:
    """Validates, normalizes, and embeds merchant questions using the indexing embedder."""

    def __init__(
        self,
        embedder: EmbeddingGenerator,
        query_instruction: str = "Represent this sentence for searching relevant passages: ",
        expected_dimension: int | None = None,
    ) -> None:
        self.embedder = embedder
        self.query_instruction = query_instruction
        self.expected_dimension = expected_dimension

    def normalize_query(self, question: str) -> str:
        """Validate non-empty query text and collapse redundant whitespace."""
        if not isinstance(question, str):
            raise QueryValidationError("Question must be a string.")

        normalized = _WHITESPACE_RE.sub(" ", question).strip()
        if not normalized:
            raise QueryValidationError("Question must not be empty or whitespace only.")
        return normalized

    def format_for_embedding(self, normalized_query: str) -> str:
        """Apply optional model-specific query prefix without mutating display text."""
        instruction = self.query_instruction.strip()
        if not instruction:
            return normalized_query
        return f"{instruction} {normalized_query}"

    def embed_query(self, question: str) -> tuple[str, np.ndarray]:
        """Validate, normalize, and embed a query into a unit-normalized float32 vector.

        Returns `(normalized_query, embedding_matrix)` where `embedding_matrix` has shape
        `(1, dimension)` compatible with `faiss.IndexFlatIP`.
        """
        normalized_query = self.normalize_query(question)
        embedding_input = self.format_for_embedding(normalized_query)

        embedding = self.embedder.embed_texts([embedding_input], batch_size=1)
        if embedding.ndim != 2 or embedding.shape[0] != 1:
            raise EmbeddingValidationError(
                f"Expected query embedding shape (1, dim), got {embedding.shape}."
            )

        if (
            self.expected_dimension is not None
            and embedding.shape[1] != self.expected_dimension
        ):
            raise EmbeddingValidationError(
                f"Query embedding dimension ({embedding.shape[1]}) does not match "
                f"expected FAISS dimension ({self.expected_dimension})."
            )

        logger.debug(
            "Embedded query (%d chars) into shape %s.",
            len(normalized_query),
            embedding.shape,
        )
        return normalized_query, np.ascontiguousarray(embedding, dtype=np.float32)
