"""Tests for FAISS dense retrieval and ChromaDB chunk hydration."""

from pathlib import Path

import numpy as np
import pytest

from app.rag.models import ChunkMetadata, FileType, TextChunk
from app.rag.retriever import FaissDenseRetriever, RetrievalError
from app.rag.schemas.retrieval import FaissSearchHit
from app.rag.vector_store import ChromaVectorStore, FaissIndexStore


def _make_unit_vec(dim: int, hot_index: int) -> np.ndarray:
    vec = np.zeros((dim,), dtype=np.float32)
    vec[hot_index] = 1.0
    return vec


def _make_chunk(
    chunk_id: str,
    source: str,
    file_type: FileType,
    text: str,
    page_number: int | None = None,
    chunk_index: int = 0,
) -> TextChunk:
    return TextChunk(
        chunk_id=chunk_id,
        text=text,
        metadata=ChunkMetadata(
            chunk_id=chunk_id,
            document_id="doc_1234",
            source=source,
            file_type=file_type,
            page_number=page_number,
            chunk_index=chunk_index,
            total_chunks=3,
            file_hash="hash_abc",
            ingested_at="2026-12-11T00:00:00+00:00",
            document_version="1.0",
            char_count=len(text),
        ),
    )


def test_faiss_retrieval_and_chroma_lookup(tmp_path: Path) -> None:
    chunks = [
        _make_chunk("c0", "PayLite_Refund_Policy.md", FileType.MARKDOWN, "Refund eligibility rules.", None, 0),
        _make_chunk("c1", "PayLite_Security_Tips.pdf", FileType.PDF, "Enable two-factor auth.", 2, 1),
        _make_chunk("c2", "notes.txt", FileType.TEXT, "Merchant settlement schedule.", None, 2),
    ]
    embeddings = np.vstack([_make_unit_vec(8, 0), _make_unit_vec(8, 1), _make_unit_vec(8, 2)])

    chroma = ChromaVectorStore(tmp_path / "chroma", collection_name="test_col")
    chroma.upsert_chunks(chunks, embeddings)

    faiss_store = FaissIndexStore(tmp_path / "faiss")
    faiss_store.build_from_embeddings([c.chunk_id for c in chunks], embeddings)
    faiss_store.save()

    retriever = FaissDenseRetriever(
        faiss_store=FaissIndexStore(tmp_path / "faiss"),
        chroma_store=chroma,
        top_k=10,
    )

    # Query aligned with c1 -> c1 must rank first with score ~1.0; fewer-than-K chunks handled cleanly.
    query_vec = _make_unit_vec(8, 1).reshape(1, -1)
    results = retriever.retrieve(query_vec, top_k=10)

    assert len(results) == 3
    assert results[0].chunk_id == "c1"
    assert results[0].source == "PayLite_Security_Tips.pdf"
    assert results[0].file_type == FileType.PDF
    assert results[0].page_number == 2
    assert results[0].chunk_index == 1
    assert np.isclose(results[0].retrieval_score, 1.0, atol=1e-5)

    # Markdown / TXT preserve page_number as None.
    md_result = next(r for r in results if r.chunk_id == "c0")
    assert md_result.page_number is None


def test_empty_and_missing_faiss_index_handled_gracefully(tmp_path: Path) -> None:
    chroma = ChromaVectorStore(tmp_path / "chroma", collection_name="empty_col")
    faiss_store = FaissIndexStore(tmp_path / "missing_faiss")

    retriever = FaissDenseRetriever(faiss_store=faiss_store, chroma_store=chroma, top_k=5)
    assert retriever.retrieve(_make_unit_vec(8, 0)) == []

    empty_faiss = FaissIndexStore(tmp_path / "empty_faiss")
    empty_faiss.build_from_embeddings([], np.empty((0, 0), dtype=np.float32), dimension=8)
    empty_faiss.save()
    retriever_empty = FaissDenseRetriever(
        faiss_store=FaissIndexStore(tmp_path / "empty_faiss"),
        chroma_store=chroma,
        top_k=5,
    )
    assert retriever_empty.retrieve(_make_unit_vec(8, 0)) == []


def test_missing_chroma_record_and_dimension_mismatch(tmp_path: Path) -> None:
    chunks = [_make_chunk("c0", "doc.md", FileType.MARKDOWN, "Present chunk.", None, 0)]
    embeddings = _make_unit_vec(8, 0).reshape(1, -1)

    chroma = ChromaVectorStore(tmp_path / "chroma", collection_name="partial_col")
    chroma.upsert_chunks(chunks, embeddings)

    faiss_store = FaissIndexStore(tmp_path / "faiss")
    # Build FAISS with two IDs while ChromaDB only has c0.
    two_vecs = np.vstack([_make_unit_vec(8, 0), _make_unit_vec(8, 1)])
    faiss_store.build_from_embeddings(["c0", "missing_chunk"], two_vecs)
    faiss_store.save()

    retriever = FaissDenseRetriever(
        faiss_store=FaissIndexStore(tmp_path / "faiss"),
        chroma_store=chroma,
        top_k=5,
    )
    hits = retriever.search_faiss(_make_unit_vec(8, 1))
    assert [h.chunk_id for h in hits] == ["missing_chunk", "c0"]

    hydrated = retriever.fetch_chunks(hits)
    assert [r.chunk_id for r in hydrated] == ["c0"]

    # Out-of-range / negative FAISS index ignored; dimension mismatch raises RetrievalError.
    with pytest.raises(RetrievalError):
        retriever.search_faiss(_make_unit_vec(4, 0))

    assert retriever.fetch_chunks([FaissSearchHit(chunk_id="ghost", retrieval_score=0.9)]) == []
