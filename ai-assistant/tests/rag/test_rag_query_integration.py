"""Integration test for the full RAG Query Pipeline using existing indexed PayLite data."""

import os

import pytest

from app.config.settings import get_settings
from app.rag.query_service import QueryService
from app.rag.schemas.query import QueryStatus


def test_integration_full_rag_query_pipeline_on_indexed_policies() -> None:
    """Exercise real BGE embeddings, indexed FAISS, ChromaDB, CrossEncoder, and Ollama."""
    if os.environ.get("RUN_RAG_INTEGRATION_TESTS") != "1":
        pytest.skip("Set RUN_RAG_INTEGRATION_TESTS=1 to run the real local models integration test.")

    settings = get_settings()
    service = QueryService(settings=settings)
    try:
        indexed = service.retriever.faiss_store.count()
        assert indexed >= settings.top_k
        assert service.retriever.faiss_store.dimension == 768
        assert service.retriever.chroma_store.count() == indexed

        response = service.query("What is PayLite's standard transaction processing fee?")
        assert response.status == QueryStatus.SUCCESS
        assert response.retrieval.retrieved_chunks == settings.top_k
        assert response.retrieval.reranked_chunks == settings.rerank_top_k
        assert len(response.answer) > 0
        assert len(response.citations) >= 1
        assert any(
            c.source == "PayLite_Fees_and_Charges_Policy.md" for c in response.citations
        )
    finally:
        service.close()
