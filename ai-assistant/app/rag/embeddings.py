"""Sentence Transformers embedding generator for document chunks."""

import logging
from typing import Any, Sequence

import numpy as np

logger = logging.getLogger(__name__)


class EmbeddingValidationError(ValueError):
    """Raised when generated embeddings fail shape, finite, or normalization checks."""


class EmbeddingGenerator:
    """Generates normalized dense embeddings using Sentence Transformers."""

    def __init__(
        self,
        model_name: str = "BAAI/bge-base-en-v1.5",
        batch_size: int = 32,
        device: str | None = None,
        model: Any = None,
        local_files_only: bool = True,
    ) -> None:
        if batch_size <= 0:
            raise ValueError(f"batch_size must be positive, got {batch_size}.")
        self.model_name = model_name
        self.batch_size = batch_size
        self.device = device
        self._model = model
        self.local_files_only = local_files_only
        self._dimension: int | None = None

    def _get_model(self) -> Any:
        """Lazily load and cache the SentenceTransformer model once per instance."""
        if self._model is None:
            from sentence_transformers import SentenceTransformer

            logger.info("Loading embedding model '%s'...", self.model_name)
            kwargs: dict[str, Any] = {}
            if self.device is not None:
                kwargs["device"] = self.device
            if self.local_files_only:
                try:
                    self._model = SentenceTransformer(
                        self.model_name,
                        local_files_only=True,
                        **kwargs,
                    )
                    return self._model
                except Exception as exc:
                    logger.debug(
                        "Local cache load failed for '%s' (%s); falling back to remote hub.",
                        self.model_name,
                        exc,
                    )
            self._model = SentenceTransformer(self.model_name, **kwargs)
        return self._model

    @property
    def dimension(self) -> int:
        """Return the embedding vector dimension of the configured model."""
        if self._dimension is None:
            model = self._get_model()
            if hasattr(model, "get_embedding_dimension"):
                dim = model.get_embedding_dimension()
            else:
                dim = model.get_sentence_embedding_dimension()
            if dim is None or int(dim) <= 0:
                raise EmbeddingValidationError(
                    f"Invalid embedding dimension '{dim}' for model '{self.model_name}'."
                )
            self._dimension = int(dim)
        return self._dimension

    def embed_texts(
        self,
        texts: Sequence[str],
        batch_size: int | None = None,
    ) -> np.ndarray:
        """Generate L2-normalized float32 embeddings for a sequence of document texts."""
        if not texts:
            return np.empty((0, self.dimension), dtype=np.float32)

        effective_batch_size = batch_size if batch_size is not None else self.batch_size
        if effective_batch_size <= 0:
            raise ValueError(f"batch_size must be positive, got {effective_batch_size}.")

        model = self._get_model()
        raw_embeddings = model.encode(
            list(texts),
            batch_size=effective_batch_size,
            normalize_embeddings=True,
            convert_to_numpy=True,
            show_progress_bar=False,
        )

        embeddings = np.asarray(raw_embeddings, dtype=np.float32)
        return self._validate_and_normalize(embeddings, expected_count=len(texts))

    def _validate_and_normalize(
        self,
        embeddings: np.ndarray,
        expected_count: int,
    ) -> np.ndarray:
        """Validate shape, finiteness, dimension consistency, and L2 normalization."""
        if embeddings.ndim != 2:
            raise EmbeddingValidationError(
                f"Expected 2D embedding array, got shape {embeddings.shape}."
            )

        if embeddings.shape[0] != expected_count:
            raise EmbeddingValidationError(
                f"Embedding count mismatch: expected {expected_count}, got {embeddings.shape[0]}."
            )

        expected_dim = self.dimension
        if embeddings.shape[1] != expected_dim:
            raise EmbeddingValidationError(
                f"Embedding dimension mismatch: expected {expected_dim}, got {embeddings.shape[1]}."
            )

        if np.isnan(embeddings).any() or np.isinf(embeddings).any():
            raise EmbeddingValidationError(
                "Generated embeddings contain NaN or infinite values."
            )

        norms = np.linalg.norm(embeddings, axis=1, keepdims=True)
        if np.any(norms <= 1e-12):
            raise EmbeddingValidationError(
                "Generated embeddings contain zero-norm vector(s) that cannot be normalized."
            )

        normalized = embeddings / norms
        return np.ascontiguousarray(normalized, dtype=np.float32)
