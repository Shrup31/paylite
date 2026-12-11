"""Cross-Encoder reranking for FAISS-retrieved document chunks."""

import logging
from typing import Any, Sequence

import numpy as np

from app.rag.schemas.retrieval import RerankedChunk, RetrievedChunk

logger = logging.getLogger(__name__)


class RerankerError(Exception):
    """Raised when Cross-Encoder loading or scoring fails."""


class CrossEncoderReranker:
    """Reranks retrieved candidate chunks using a locally cached Cross-Encoder."""

    def __init__(
        self,
        model_name: str = "cross-encoder/ms-marco-MiniLM-L-6-v2",
        top_k: int = 5,
        batch_size: int = 16,
        local_files_only: bool = True,
        min_rerank_score: float | None = None,
        model: Any = None,
    ) -> None:
        if top_k <= 0:
            raise ValueError(f"top_k must be positive, got {top_k}.")
        if batch_size <= 0:
            raise ValueError(f"batch_size must be positive, got {batch_size}.")

        self.model_name = model_name
        self.top_k = top_k
        self.batch_size = batch_size
        self.local_files_only = local_files_only
        self.min_rerank_score = min_rerank_score
        self._model = model

    def _get_model(self) -> Any:
        """Load and cache the CrossEncoder model once per instance."""
        if self._model is None:
            from sentence_transformers import CrossEncoder

            logger.info(
                "Loading Cross-Encoder model '%s' (local_files_only=%s)...",
                self.model_name,
                self.local_files_only,
            )
            try:
                self._model = CrossEncoder(
                    self.model_name,
                    local_files_only=self.local_files_only,
                )
            except Exception as exc:
                raise RerankerError(
                    f"Failed to load Cross-Encoder '{self.model_name}': {exc}"
                ) from exc
        return self._model

    def rerank(
        self,
        query: str,
        candidates: Sequence[RetrievedChunk],
        top_k: int | None = None,
        min_rerank_score: float | None = None,
    ) -> list[RerankedChunk]:
        """Score query-chunk pairs in batches and return the top reranked chunks."""
        if not candidates:
            return []

        effective_top_k = top_k if top_k is not None else self.top_k
        if effective_top_k <= 0:
            raise ValueError(f"top_k must be positive, got {effective_top_k}.")

        model = self._get_model()
        pairs = [(query, chunk.text) for chunk in candidates]

        try:
            raw_scores = model.predict(
                pairs,
                batch_size=self.batch_size,
                show_progress_bar=False,
            )
        except Exception as exc:
            raise RerankerError(f"Cross-Encoder prediction failed: {exc}") from exc

        scores = np.asarray(raw_scores, dtype=np.float64).reshape(-1)
        if len(scores) != len(candidates):
            raise RerankerError(
                f"Cross-Encoder score count ({len(scores)}) does not match "
                f"candidate count ({len(candidates)})."
            )
        if np.isnan(scores).any() or np.isinf(scores).any():
            raise RerankerError("Cross-Encoder returned NaN or infinite scores.")

        threshold = (
            min_rerank_score if min_rerank_score is not None else self.min_rerank_score
        )

        reranked: list[RerankedChunk] = []
        for chunk, score in zip(candidates, scores):
            score_val = float(score)
            if threshold is not None and score_val < threshold:
                continue
            reranked.append(
                RerankedChunk(
                    **chunk.model_dump(),
                    rerank_score=score_val,
                )
            )

        reranked.sort(
            key=lambda item: (item.rerank_score, item.retrieval_score),
            reverse=True,
        )
        return reranked[:effective_top_k]
