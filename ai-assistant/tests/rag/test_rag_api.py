"""Tests for the FastAPI POST /api/v1/rag/query endpoint."""

from fastapi.testclient import TestClient

from app.agent.prompt_templates import AGENT_SYSTEM_PROMPT
from app.agent.tool_selector import AgentDecision
from app.llm.llm_client import LLMConnectionError, LLMTimeoutError
from app.main import create_app
from app.rag.query_service import INSUFFICIENT_CONTEXT_ANSWER
from app.rag.schemas.query import (
    Citation,
    QueryStatus,
    RAGQueryResponse,
    RAGRetrievalResult,
    RetrievalSummary,
    RetrievedEvidence,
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


def test_rag_query_reuses_retrieve_evidence_and_agent_synthesis_prompt() -> None:
    class FakeLLMClient:
        def __init__(self, response: AgentDecision | None = None, exc: Exception | None = None) -> None:
            self._response = response
            self._exc = exc
            self.calls: int = 0
            self.last_messages: list[dict] = []
            self.last_schema = None

        def chat_structured(self, messages, schema_model, **kwargs):
            self.calls += 1
            self.last_messages = list(messages)
            self.last_schema = schema_model
            if self._exc is not None:
                raise self._exc
            assert self._response is not None
            return self._response

    class RetrievalCapableService:
        def __init__(self, retrieval_result: RAGRetrievalResult, llm_client: FakeLLMClient) -> None:
            self._retrieval_result = retrieval_result
            self.llm_client = llm_client
            self.retrieve_calls: list[str] = []

        def query(self, question: str) -> RAGQueryResponse:
            raise AssertionError("Direct QueryService.query() should not be bypassed into duplicate retrieval.")

        def retrieve_evidence(self, question: str) -> RAGRetrievalResult:
            self.retrieve_calls.append(question)
            return self._retrieval_result

        def close(self) -> None:
            pass

    retrieval_hit = RAGRetrievalResult(
        question="What are the refund eligibility conditions?",
        has_evidence=True,
        results=[
            RetrievedEvidence(
                text="Approved refunds take 5 to 7 business days.",
                source="PayLite_Refund_Policy.md",
                chunk_id="c0b59e8ec8802434_c0005",
                citation="CIT-001",
                source_reference=1,
                page_number=None,
                page=None,
                retrieval_score=0.72,
                rerank_score=3.45,
            )
        ],
        citations=[
            Citation(
                source="PayLite_Refund_Policy.md",
                page_number=None,
                chunk_id="c0b59e8ec8802434_c0005",
                source_reference=1,
            )
        ],
        retrieval=RetrievalSummary(retrieved_chunks=10, reranked_chunks=1),
        status=QueryStatus.SUCCESS,
        timings_ms={"embed_ms": 10.0, "retrieve_ms": 2.0, "rerank_ms": 5.0, "total_ms": 17.0},
    )
    fake_llm = FakeLLMClient(
        response=AgentDecision(
            action="final_response",
            response="Approved refunds take 5 to 7 business days.",
            cited_sources=[1, 99],
        )
    )
    service = RetrievalCapableService(retrieval_hit, fake_llm)
    app = create_app(warmup=False, query_service=service)

    with TestClient(app) as client:
        resp = client.post(
            "/api/v1/rag/query",
            json={"question": "What are the refund eligibility conditions?"},
        )
        assert resp.status_code == 200
        body = resp.json()
        assert service.retrieve_calls == ["refund eligibility conditions"]
        assert body["question"] == "What are the refund eligibility conditions?"
        assert fake_llm.calls == 1
        assert fake_llm.last_schema is AgentDecision
        assert AGENT_SYSTEM_PROMPT in fake_llm.last_messages[0]["content"]
        assert "<available_tools>" in fake_llm.last_messages[0]["content"]
        assert any("<retrieved_evidence>" in m.get("content", "") for m in fake_llm.last_messages)
        assert any("Approved refunds take 5 to 7 business days." in m.get("content", "") for m in fake_llm.last_messages)
        assert body["status"] == "SUCCESS"
        assert body["answer"] == "Approved refunds take 5 to 7 business days."
        assert len(body["citations"]) == 1
        assert body["citations"][0]["chunk_id"] == "c0b59e8ec8802434_c0005"
        assert len(body["results"]) == 1

    # Insufficient context skips LLM invocation and returns INSUFFICIENT_CONTEXT.
    empty_retrieval = RAGRetrievalResult(
        question="Does PayLite cover spaceflight?",
        has_evidence=False,
        results=[],
        citations=[],
        retrieval=RetrievalSummary(retrieved_chunks=0, reranked_chunks=0),
        status=QueryStatus.INSUFFICIENT_CONTEXT,
        timings_ms={"embed_ms": 8.0, "retrieve_ms": 1.0, "rerank_ms": 0.0, "total_ms": 9.0},
    )
    empty_llm = FakeLLMClient(response=AgentDecision(action="final_response", response="unused", cited_sources=[]))
    empty_service = RetrievalCapableService(empty_retrieval, empty_llm)
    app_empty = create_app(warmup=False, query_service=empty_service)

    with TestClient(app_empty) as client:
        resp_empty = client.post("/api/v1/rag/query", json={"question": "Does PayLite cover spaceflight?"})
        assert resp_empty.status_code == 200
        empty_body = resp_empty.json()
        assert empty_llm.calls == 0
        assert empty_body["status"] == "INSUFFICIENT_CONTEXT"
        assert empty_body["answer"] == INSUFFICIENT_CONTEXT_ANSWER
        assert empty_body["citations"] == []

    # Unexpected tool_call decision does not execute extra tools or fall back silently; returns 502.
    tool_call_llm = FakeLLMClient(
        response=AgentDecision(
            action="tool_call",
            tool_name="search_policies",
            arguments={"query": "refund policy"},
        )
    )
    tool_call_service = RetrievalCapableService(retrieval_hit, tool_call_llm)
    with TestClient(create_app(warmup=False, query_service=tool_call_service)) as client:
        bad_action_resp = client.post("/api/v1/rag/query", json={"question": "What is the refund policy?"})
        assert bad_action_resp.status_code == 502
        assert tool_call_llm.calls == 1
        assert len(tool_call_service.retrieve_calls) == 1

    # Empty final_response does not fall back silently; returns 502.
    empty_resp_llm = FakeLLMClient(
        response=AgentDecision(action="final_response", response="   ", cited_sources=[])
    )
    empty_resp_service = RetrievalCapableService(retrieval_hit, empty_resp_llm)
    with TestClient(create_app(warmup=False, query_service=empty_resp_service)) as client:
        empty_ans_resp = client.post("/api/v1/rag/query", json={"question": "What is the refund policy?"})
        assert empty_ans_resp.status_code == 502
        assert empty_resp_llm.calls == 1

    # LLM errors still map cleanly to HTTP 503/504, and /api/v1/rag/search auth remains intact.
    down_service = RetrievalCapableService(retrieval_hit, FakeLLMClient(exc=LLMConnectionError("down")))
    with TestClient(create_app(warmup=False, query_service=down_service)) as client:
        assert client.post("/api/v1/rag/query", json={"question": "What is the refund fee?"}).status_code == 503
        assert client.post("/api/v1/rag/search", json={"question": "refunds"}).status_code == 401
