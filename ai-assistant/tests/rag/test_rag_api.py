"""Tests for the FastAPI POST /api/v1/rag/query endpoint."""

from fastapi.testclient import TestClient

from app.llm.llm_client import LLMConnectionError, LLMTimeoutError
from app.main import create_app
from app.rag.schemas.query import (
    Citation,
    QueryStatus,
    RAGQueryResponse,
    RetrievalSummary,
)


class StubQueryService:
    """Lightweight stub matching QueryService interface for FastAPI endpoint tests."""

    def __init__(self, response: RAGQueryResponse | None = None, exc: Exception | None = None) -> None:
        self._response = response
        self._exc = exc

    def query(self, question: str) -> RAGQueryResponse:
        if self._exc is not None:
            raise self._exc
        assert self._response is not None
        return self._response

    def close(self) -> None:
        pass


def test_rag_query_endpoint_success() -> None:
    stub = StubQueryService(
        response=RAGQueryResponse(
            question="When will I receive my refund?",
            answer="Approved refunds are processed within 5 to 7 business days.",
            citations=[
                Citation(
                    source="PayLite_Refund_Policy.md",
                    page_number=None,
                    chunk_id="c0b59e8ec8802434_c0005",
                    source_reference=1,
                )
            ],
            retrieval=RetrievalSummary(retrieved_chunks=10, reranked_chunks=5),
            status=QueryStatus.SUCCESS,
        )
    )
    app = create_app(warmup=False, query_service=stub)

    with TestClient(app) as client:
        health = client.get("/health")
        assert health.status_code == 200

        resp = client.post("/api/v1/rag/query", json={"question": "When will I receive my refund?"})
        assert resp.status_code == 200
        body = resp.json()
        assert body["status"] == "SUCCESS"
        assert body["citations"][0]["source"] == "PayLite_Refund_Policy.md"
        assert body["citations"][0]["page_number"] is None
        assert body["retrieval"] == {"retrieved_chunks": 10, "reranked_chunks": 5}


def test_rag_query_endpoint_validation_and_error_handling() -> None:
    app_ok = create_app(
        warmup=False,
        query_service=StubQueryService(
            response=RAGQueryResponse(
                question="unused",
                answer="unused",
                citations=[],
                retrieval=RetrievalSummary(retrieved_chunks=0, reranked_chunks=0),
                status=QueryStatus.INSUFFICIENT_CONTEXT,
            )
        ),
    )
    with TestClient(app_ok) as client:
        empty_resp = client.post("/api/v1/rag/query", json={"question": "   "})
        assert empty_resp.status_code == 422

    app_down = create_app(warmup=False, query_service=StubQueryService(exc=LLMConnectionError("down")))
    with TestClient(app_down) as client:
        err_resp = client.post("/api/v1/rag/query", json={"question": "What are the fees?"})
        assert err_resp.status_code == 503

    app_timeout = create_app(warmup=False, query_service=StubQueryService(exc=LLMTimeoutError("slow")))
    with TestClient(app_timeout) as client:
        timeout_resp = client.post("/api/v1/rag/query", json={"question": "What are the fees?"})
        assert timeout_resp.status_code == 504
