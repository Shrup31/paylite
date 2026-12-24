"""End-to-end unit tests for QueryService orchestration."""

import json
from pathlib import Path

import httpx
import numpy as np
import pytest

from app.config.settings import Settings
from app.llm.llm_client import LLMConnectionError, OllamaClient
from app.rag.context_builder import ContextBuilder
from app.rag.embeddings import EmbeddingGenerator
from app.rag.models import ChunkMetadata, FileType, TextChunk
from app.rag.query_processor import QueryProcessor
from app.rag.query_service import INSUFFICIENT_CONTEXT_ANSWER, QueryService
from app.rag.reranker import CrossEncoderReranker
from app.rag.retriever import FaissDenseRetriever
from app.rag.schemas.query import QueryStatus
from app.rag.vector_store import ChromaVectorStore, FaissIndexStore


class UnitFakeEmbeddingModel:
    def get_embedding_dimension(self) -> int:
        return 4

    def encode(self, sentences, **kwargs) -> np.ndarray:
        return np.array([[1.0, 0.0, 0.0, 0.0] for _ in sentences], dtype=np.float32)


class UnitFakeCrossEncoder:
    def predict(self, pairs, **kwargs) -> np.ndarray:
        # Score the second chunk higher when both refund and fee chunks exist.
        return np.array([0.2 + idx * 0.5 for idx in range(len(pairs))], dtype=np.float32)


def _setup_service_with_data(
    tmp_path: Path,
    ollama_handler,
    min_similarity_score: float | None = None,
    min_rerank_score: float | None = None,
) -> QueryService:
    chunks = [
        TextChunk(
            chunk_id="doc1_c0000",
            text="Standard transaction processing fee is 1.5% plus applicable taxes.",
            metadata=ChunkMetadata(
                chunk_id="doc1_c0000",
                document_id="doc1",
                source="PayLite_Fees_and_Charges_Policy.md",
                file_type=FileType.MARKDOWN,
                page_number=None,
                chunk_index=0,
                total_chunks=1,
                file_hash="h1",
                ingested_at="2026-12-11T00:00:00+00:00",
                char_count=66,
            ),
        ),
        TextChunk(
            chunk_id="doc2_c0000",
            text="Enable MFA to protect your PayLite merchant dashboard.",
            metadata=ChunkMetadata(
                chunk_id="doc2_c0000",
                document_id="doc2",
                source="PayLite_Security_Tips.pdf",
                file_type=FileType.PDF,
                page_number=2,
                chunk_index=0,
                total_chunks=1,
                file_hash="h2",
                ingested_at="2026-12-11T00:00:00+00:00",
                char_count=54,
            ),
        ),
    ]
    embeddings = np.array(
        [[1.0, 0.0, 0.0, 0.0], [0.9, 0.4358899, 0.0, 0.0]],
        dtype=np.float32,
    )

    chroma = ChromaVectorStore(tmp_path / "chroma", collection_name="svc_test")
    chroma.upsert_chunks(chunks, embeddings)

    faiss_store = FaissIndexStore(tmp_path / "faiss")
    faiss_store.build_from_embeddings([c.chunk_id for c in chunks], embeddings)
    faiss_store.save()

    retriever = FaissDenseRetriever(
        faiss_store=FaissIndexStore(tmp_path / "faiss"),
        chroma_store=chroma,
        top_k=10,
        min_similarity_score=min_similarity_score,
    )
    query_processor = QueryProcessor(
        embedder=EmbeddingGenerator(model=UnitFakeEmbeddingModel()),
        expected_dimension=4,
    )
    reranker = CrossEncoderReranker(
        top_k=5,
        min_rerank_score=min_rerank_score,
        model=UnitFakeCrossEncoder(),
    )
    http_client = httpx.Client(
        base_url="http://localhost:11434",
        transport=httpx.MockTransport(ollama_handler),
    )
    llm_client = OllamaClient(http_client=http_client)

    return QueryService(
        settings=Settings(
            chroma_persist_dir=tmp_path / "chroma",
            faiss_index_dir=tmp_path / "faiss",
        ),
        query_processor=query_processor,
        retriever=retriever,
        reranker=reranker,
        context_builder=ContextBuilder(max_context_chunks=5),
        llm_client=llm_client,
    )


def test_query_service_end_to_end_and_rejects_invalid_llm_citation(tmp_path: Path) -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "message": {
                    "role": "assistant",
                    "content": json.dumps(
                        {
                            "answer": "Enable MFA and review the 1.5% processing fee.",
                            # 99 is invalid and must be stripped by CitationHandler.
                            "cited_sources": [1, 2, 99],
                        }
                    ),
                }
            },
        )

    service = _setup_service_with_data(tmp_path, handler)
    response = service.query("  What are the security and fee rules? ")

    assert response.status == QueryStatus.SUCCESS
    assert response.question == "What are the security and fee rules?"
    assert response.retrieval.retrieved_chunks == 2
    assert response.retrieval.reranked_chunks == 2
    # doc2 scored higher in UnitFakeCrossEncoder -> [Source 1] is PDF page 2, [Source 2] is MD.
    assert len(response.citations) == 2
    assert response.citations[0].source == "PayLite_Security_Tips.pdf"
    assert response.citations[0].page_number == 2
    assert response.citations[1].source == "PayLite_Fees_and_Charges_Policy.md"
    assert response.citations[1].page_number is None


def test_query_service_insufficient_context_skips_llm(tmp_path: Path) -> None:
    llm_called = False

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal llm_called
        llm_called = True
        return httpx.Response(200, json={})

    # Threshold higher than any score filters out all candidates before calling Ollama.
    service = _setup_service_with_data(tmp_path, handler, min_rerank_score=5.0)
    response = service.query("What is PayLite's cryptocurrency policy?")

    assert llm_called is False
    assert response.status == QueryStatus.INSUFFICIENT_CONTEXT
    assert response.answer == INSUFFICIENT_CONTEXT_ANSWER
    assert response.citations == []


def test_query_service_propagates_ollama_error(tmp_path: Path) -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("Ollama down", request=request)

    service = _setup_service_with_data(tmp_path, handler)
    with pytest.raises(LLMConnectionError):
        service.query("What is the refund fee?")


def test_query_service_answers_non_paylite_indexed_document_and_uses_generic_prompt(
    tmp_path: Path,
) -> None:
    captured_payload: dict = {}

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal captured_payload
        captured_payload = json.loads(request.content.decode("utf-8"))
        return httpx.Response(
            200,
            json={
                "message": {
                    "role": "assistant",
                    "content": json.dumps(
                        {
                            "answer": "Urban precincts allow 300 to 1,500 registered voters.",
                            "cited_sources": [1],
                        }
                    ),
                }
            },
        )

    chunk = TextChunk(
        chunk_id="wv_c0001",
        text="Each precinct within any urban center shall contain not less than 300, nor more than 1,500 registered voters.",
        metadata=ChunkMetadata(
            chunk_id="wv_c0001",
            document_id="wvdoc",
            source="WVCode-§3.pdf",
            file_type=FileType.PDF,
            page_number=8,
            chunk_index=0,
            total_chunks=1,
            file_hash="hwv",
            ingested_at="2026-12-23T00:00:00+00:00",
            char_count=108,
        ),
    )
    embeddings = np.array([[1.0, 0.0, 0.0, 0.0]], dtype=np.float32)

    chroma = ChromaVectorStore(tmp_path / "chroma_ext", collection_name="ext_test")
    chroma.upsert_chunks([chunk], embeddings)
    faiss_store = FaissIndexStore(tmp_path / "faiss_ext")
    faiss_store.build_from_embeddings([chunk.chunk_id], embeddings)
    faiss_store.save()

    service = QueryService(
        settings=Settings(
            chroma_persist_dir=tmp_path / "chroma_ext",
            faiss_index_dir=tmp_path / "faiss_ext",
        ),
        query_processor=QueryProcessor(
            embedder=EmbeddingGenerator(model=UnitFakeEmbeddingModel()),
            expected_dimension=4,
        ),
        retriever=FaissDenseRetriever(
            faiss_store=FaissIndexStore(tmp_path / "faiss_ext"),
            chroma_store=chroma,
            top_k=5,
        ),
        reranker=CrossEncoderReranker(top_k=5, model=UnitFakeCrossEncoder()),
        context_builder=ContextBuilder(max_context_chunks=5),
        llm_client=OllamaClient(
            http_client=httpx.Client(
                base_url="http://localhost:11434",
                transport=httpx.MockTransport(handler),
            )
        ),
    )

    response = service.query("What are the urban precinct voter limits?")
    assert response.status == QueryStatus.SUCCESS
    assert "300" in response.answer
    assert len(response.citations) == 1
    assert response.citations[0].source == "WVCode-§3.pdf"
    assert response.citations[0].page_number == 8
    system_msg = captured_payload["messages"][0]["content"]
    assert "regardless of subject domain" in system_msg
    assert "indexed knowledge base" in system_msg
