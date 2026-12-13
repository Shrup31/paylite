"""Tests for Cross-Encoder reranking."""

from typing import Sequence

import numpy as np
import pytest

from app.rag.models import FileType
from app.rag.reranker import CrossEncoderReranker
from app.rag.schemas.retrieval import RetrievedChunk


class FakeCrossEncoder:
    """Deterministic fake CrossEncoder returning preset relevance scores."""

    def __init__(self, scores: Sequence[float]) -> None:
        self.scores = list(scores)
        self.received_pairs: list[tuple[str, str]] = []

    def predict(
        self,
        pairs: Sequence[tuple[str, str]],
        batch_size: int = 16,
        show_progress_bar: bool = False,
    ) -> np.ndarray:
        self.received_pairs = list(pairs)
        return np.array(self.scores, dtype=np.float32)


def _retrieved(chunk_id: str, retrieval_score: float, text: str) -> RetrievedChunk:
    return RetrievedChunk(
        chunk_id=chunk_id,
        document_id="doc_1",
        source=f"{chunk_id}.md",
        file_type=FileType.MARKDOWN,
        page_number=None,
        chunk_index=0,
        text=text,
        retrieval_score=retrieval_score,
    )


def test_reranker_sorts_preserves_faiss_score_and_limits_top_k() -> None:
    candidates = [
        _retrieved("c1", 0.91, "Refund policy overview."),
        _retrieved("c2", 0.72, "Payout schedule timelines."),
        _retrieved("c3", 0.85, "Transaction fee breakdown."),
    ]
    fake_ce = FakeCrossEncoder(scores=[0.12, 0.95, 0.44])
    reranker = CrossEncoderReranker(top_k=2, model=fake_ce)

    results = reranker.rerank("When do I receive payouts?", candidates)

    assert len(results) == 2
    assert [r.chunk_id for r in results] == ["c2", "c3"]
    assert results[0].rerank_score == pytest.approx(0.95, abs=1e-5)
    assert results[0].retrieval_score == pytest.approx(0.72, abs=1e-5)
    assert results[1].rerank_score == pytest.approx(0.44, abs=1e-5)
    assert results[1].retrieval_score == pytest.approx(0.85, abs=1e-5)
    assert len(fake_ce.received_pairs) == 3


def test_reranker_empty_candidates_and_threshold() -> None:
    reranker = CrossEncoderReranker(top_k=5, model=FakeCrossEncoder([]))
    assert reranker.rerank("anything", []) == []

    candidates = [
        _retrieved("c1", 0.8, "Low relevance text."),
        _retrieved("c2", 0.9, "High relevance text."),
    ]
    filtered = CrossEncoderReranker(
        top_k=5,
        min_rerank_score=0.5,
        model=FakeCrossEncoder([0.1, 0.8]),
    ).rerank("query", candidates)
    assert [r.chunk_id for r in filtered] == ["c2"]
