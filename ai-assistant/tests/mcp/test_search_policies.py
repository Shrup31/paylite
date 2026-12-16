"""Tests for the `search_policies` MCP tool."""

from app.auth.auth_context import RequestScopedAuthContextProvider, StaticAuthContextProvider
from app.llm.llm_client import LLMConnectionError
from app.mcp.dependencies import MCPDependencies
from app.mcp.tools.search_policies import (
    agent_retrieval_only_scope,
    execute_search_policies,
)
from app.rag.query_service import INSUFFICIENT_CONTEXT_ANSWER
from app.rag.schemas.query import (
    Citation,
    QueryStatus,
    RAGQueryResponse,
    RAGRetrievalResult,
    RetrievalSummary,
    RetrievedEvidence,
)
from tests.mcp_helpers import StubQueryService, make_auth_context


def test_search_policies_returns_answer_and_citations(mcp_deps: MCPDependencies) -> None:
    stub = StubQueryService(
        response=RAGQueryResponse(
            question="What is the standard processing fee?",
            answer="The standard transaction processing fee is 1.5% plus applicable taxes.",
            citations=[
                Citation(
                    source="PayLite_Fees_and_Charges_Policy.md",
                    page_number=None,
                    chunk_id="d53b283990989d2c_c0004",
                    source_reference=1,
                )
            ],
            retrieval=RetrievalSummary(retrieved_chunks=10, reranked_chunks=5),
            status=QueryStatus.SUCCESS,
        )
    )
    mcp_deps._query_service = stub

    result = execute_search_policies("What is the standard processing fee?", mcp_deps)

    assert result.success is True
    assert "1.5%" in result.answer
    assert len(result.sources) == 1
    assert result.sources[0].source == "PayLite_Fees_and_Charges_Policy.md"
    assert result.sources[0].page_number is None
    assert stub.calls == ["What is the standard processing fee?"]


def test_search_policies_handles_insufficient_context(mcp_deps: MCPDependencies) -> None:
    mcp_deps._query_service = StubQueryService(
        response=RAGQueryResponse(
            question="Does PayLite support Dogecoin?",
            answer=INSUFFICIENT_CONTEXT_ANSWER,
            citations=[],
            retrieval=RetrievalSummary(retrieved_chunks=0, reranked_chunks=0),
            status=QueryStatus.INSUFFICIENT_CONTEXT,
        )
    )

    result = execute_search_policies("Does PayLite support Dogecoin?", mcp_deps)

    assert result.success is True
    assert result.answer == INSUFFICIENT_CONTEXT_ANSWER
    assert result.sources == []
    assert result.message is not None


def test_search_policies_handles_rag_failure_and_empty_input(mcp_deps: MCPDependencies) -> None:
    empty_res = execute_search_policies("   ", mcp_deps)
    assert empty_res.success is False
    assert empty_res.error_code == "INVALID_INPUT"

    mcp_deps._query_service = StubQueryService(
        exc=LLMConnectionError("http://localhost:11434 unreachable")
    )
    err_res = execute_search_policies("What are the refund timelines?", mcp_deps)
    assert err_res.success is False
    assert err_res.error_code == "RAG_QUERY_FAILED"
    assert "localhost" not in (err_res.message or "")


def test_search_policies_requires_authentication_not_payment_permissions(
    mcp_deps: MCPDependencies,
) -> None:
    mcp_deps.auth_provider = RequestScopedAuthContextProvider()
    unauth_res = execute_search_policies("What is the refund policy?", mcp_deps)
    assert unauth_res.success is False
    assert unauth_res.error_code == "AUTHENTICATION_REQUIRED"

    mcp_deps._query_service = StubQueryService(
        response=RAGQueryResponse(
            question="What is the refund policy?",
            answer="Approved refunds are processed within 5 to 7 business days.",
            citations=[],
            retrieval=RetrievalSummary(retrieved_chunks=2, reranked_chunks=1),
            status=QueryStatus.SUCCESS,
        )
    )
    mcp_deps.auth_provider = StaticAuthContextProvider(make_auth_context(permissions=[]))
    res = execute_search_policies("What is the refund policy?", mcp_deps)
    assert res.success is True
    assert "5 to 7 business days" in res.answer


def test_search_policies_handles_long_valid_query(mcp_deps: MCPDependencies) -> None:
    long_query = (
        "Please explain PayLite's refund eligibility timelines, processing fees, "
        "chargeback rules, and settlement schedules for international card payments " * 30
    ).strip()
    assert len(long_query) > 2000

    stub = StubQueryService(
        response=RAGQueryResponse(
            question=long_query,
            answer="Refunds settle within 5 to 7 business days; standard fee is 1.5% plus taxes.",
            citations=[
                Citation(
                    source="PayLite_Refund_Policy.md",
                    page_number=None,
                    chunk_id="c0b59e8ec8802434_c0001",
                    source_reference=1,
                )
            ],
            retrieval=RetrievalSummary(retrieved_chunks=10, reranked_chunks=5),
            status=QueryStatus.SUCCESS,
        )
    )
    mcp_deps._query_service = stub

    res = execute_search_policies(long_query, mcp_deps)
    assert res.success is True
    assert "5 to 7 business days" in res.answer
    assert len(res.sources) == 1
    assert stub.calls == [long_query]


def test_search_policies_retrieval_only_scope_returns_evidence_and_no_evidence(
    mcp_deps: MCPDependencies,
) -> None:
    class RetrievalCapableStub:
        def __init__(self, retrieval_res: RAGRetrievalResult) -> None:
            self._retrieval_res = retrieval_res
            self.query_calls = 0
            self.retrieve_calls: list[str] = []

        def query(self, question: str) -> RAGQueryResponse:
            self.query_calls += 1
            raise AssertionError("query() should not be called in retrieval_only scope")

        def retrieve_evidence(self, question: str) -> RAGRetrievalResult:
            self.retrieve_calls.append(question)
            return self._retrieval_res

    stub_hit = RetrievalCapableStub(
        RAGRetrievalResult(
            question="settlement charges",
            has_evidence=True,
            results=[
                RetrievedEvidence(
                    text="Standard settlements have no separate PayLite platform settlement fee.",
                    source="PayLite_Fees_and_Charges_Policy.md",
                    chunk_id="d53b283990989d2c_c0005",
                    citation="CIT-001",
                    source_reference=1,
                    page_number=None,
                    page=None,
                )
            ],
            citations=[
                Citation(
                    source="PayLite_Fees_and_Charges_Policy.md",
                    page_number=None,
                    chunk_id="d53b283990989d2c_c0005",
                    source_reference=1,
                )
            ],
            retrieval=RetrievalSummary(retrieved_chunks=10, reranked_chunks=5),
            status=QueryStatus.SUCCESS,
            timings_ms={"embed_ms": 12.0, "retrieve_ms": 2.0, "rerank_ms": 40.0},
        )
    )
    mcp_deps._query_service = stub_hit

    with agent_retrieval_only_scope(True):
        res = execute_search_policies("settlement charges", mcp_deps)

    assert stub_hit.query_calls == 0
    assert stub_hit.retrieve_calls == ["settlement charges"]
    assert res.success is True
    assert res.has_evidence is True
    assert res.query == "settlement charges"
    assert len(res.results) == 1
    assert res.results[0].citation == "CIT-001"
    assert "no separate PayLite platform settlement fee" in res.results[0].text
    assert res.metadata["retrieved_count"] == 10
    assert res.metadata["reranked_count"] == 5

    stub_empty = RetrievalCapableStub(
        RAGRetrievalResult(
            question="unsupported topic",
            has_evidence=False,
            results=[],
            citations=[],
            retrieval=RetrievalSummary(retrieved_chunks=0, reranked_chunks=0),
            status=QueryStatus.INSUFFICIENT_CONTEXT,
            timings_ms={"embed_ms": 10.0, "retrieve_ms": 1.0, "rerank_ms": 0.0},
        )
    )
    mcp_deps._query_service = stub_empty

    with agent_retrieval_only_scope(True):
        empty_res = execute_search_policies("unsupported topic", mcp_deps)

    assert empty_res.success is True
    assert empty_res.has_evidence is False
    assert empty_res.results == []
    assert empty_res.message is not None
