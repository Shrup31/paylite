"""Tests for query validation, normalization, and dense query embedding."""

import hashlib
from typing import Sequence

import numpy as np
import pytest

from app.rag.embeddings import EmbeddingGenerator, EmbeddingValidationError
from app.rag.query_processor import QueryProcessor, QueryValidationError


class FakeEmbeddingModel:
    """Deterministic fake SentenceTransformer model capturing encoded inputs."""

    def __init__(self, dim: int = 768) -> None:
        self.dim = dim
        self.seen_inputs: list[str] = []

    def get_embedding_dimension(self) -> int:
        return self.dim

    def encode(
        self,
        sentences: Sequence[str],
        batch_size: int = 32,
        normalize_embeddings: bool = True,
        convert_to_numpy: bool = True,
        show_progress_bar: bool = False,
    ) -> np.ndarray:
        self.seen_inputs.extend(sentences)
        vectors = []
        for text in sentences:
            digest = hashlib.sha256(text.encode("utf-8")).digest()
            seed = int.from_bytes(digest[:4], "little")
            vec = np.random.default_rng(seed).normal(size=self.dim).astype(np.float32) * 3.0
            vectors.append(vec)
        return np.vstack(vectors)


@pytest.mark.parametrize("bad_question", ["", "   ", "\n\t  "])
def test_empty_question_raises_validation_error(bad_question: str) -> None:
    embedder = EmbeddingGenerator(model=FakeEmbeddingModel())
    processor = QueryProcessor(embedder=embedder)

    with pytest.raises(QueryValidationError):
        processor.embed_query(bad_question)


def test_whitespace_normalization_and_instruction_prefix() -> None:
    fake_model = FakeEmbeddingModel(dim=768)
    embedder = EmbeddingGenerator(model=fake_model, batch_size=1)
    processor = QueryProcessor(
        embedder=embedder,
        query_instruction="Represent this sentence for searching relevant passages: ",
        expected_dimension=768,
    )

    normalized, vector = processor.embed_query("  What   are\nPayLite's\trefund   rules?  ")

    assert normalized == "What are PayLite's refund rules?"
    assert fake_model.seen_inputs == [
        "Represent this sentence for searching relevant passages: What are PayLite's refund rules?"
    ]
    assert vector.dtype == np.float32
    assert vector.shape == (1, 768)
    assert np.isclose(np.linalg.norm(vector[0]), 1.0, atol=1e-5)


def test_dimension_compatibility_mismatch_raises() -> None:
    embedder = EmbeddingGenerator(model=FakeEmbeddingModel(dim=384))
    processor = QueryProcessor(embedder=embedder, expected_dimension=768)

    with pytest.raises(EmbeddingValidationError):
        processor.embed_query("What is the processing fee?")
