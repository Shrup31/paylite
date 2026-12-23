"""MCP tool: search_policies — answers policy questions via the existing RAG QueryService."""

from contextlib import contextmanager
from contextvars import ContextVar
import logging
import time
from typing import Iterator

from app.auth.authorization import authorize_tool_execution
from app.clients.base import resolve_correlation_id
from app.clients.exceptions import PayLiteClientError
from app.llm.llm_client import LLMError
from app.mcp.dependencies import MCPDependencies
from app.mcp.errors import InvalidToolInputError, MCPToolError, sanitize_client_error
from app.mcp.schemas import (
    PolicyEvidenceItem,
    PolicySourceCitation,
    SearchPoliciesResponse,
)
from app.rag.embeddings import EmbeddingValidationError
from app.rag.query_processor import QueryValidationError
from app.rag.reranker import RerankerError
from app.rag.retriever import RetrievalError
from app.rag.schemas.query import QueryStatus

logger = logging.getLogger(__name__)

_AGENT_RETRIEVAL_ONLY: ContextVar[bool] = ContextVar(
    "paylite_agent_retrieval_only", default=False
)


@contextmanager
def agent_retrieval_only_scope(enabled: bool = True) -> Iterator[None]:
    """Skip redundant inner RAG LLM synthesis when the agent synthesizes the answer."""
    token = _AGENT_RETRIEVAL_ONLY.set(enabled)
    try:
        yield
    finally:
        _AGENT_RETRIEVAL_ONLY.reset(token)


def execute_search_policies(query: str, deps: MCPDependencies) -> SearchPoliciesResponse:
    """Execute the `search_policies` tool using the shared RAG `QueryService`."""
    corr_id = resolve_correlation_id(None)
    start = time.perf_counter()

    try:
        auth = deps.auth_provider.get_current_auth_context()
        authorize_tool_execution(auth, "search_policies")

        if not isinstance(query, str) or not query.strip():
            raise InvalidToolInputError("Query must be a non-empty policy question.")

        clean_query = query.strip()
        qs = deps.get_query_service()
        retrieval_only = _AGENT_RETRIEVAL_ONLY.get() and hasattr(qs, "retrieve_evidence")

        if retrieval_only:
            rag_retrieval = qs.retrieve_evidence(clean_query)
            results = [
                PolicyEvidenceItem(
                    text=item.text,
                    source=item.source,
                    chunk_id=item.chunk_id,
                    citation=item.citation,
                    source_reference=item.source_reference,
                    page_number=item.page_number,
                    page=item.page_number,
                )
                for item in rag_retrieval.results
            ]
            sources = [
                PolicySourceCitation(
                    source=c.source,
                    page_number=c.page_number,
                    chunk_id=c.chunk_id,
                    source_reference=c.source_reference,
                )
                for c in rag_retrieval.citations
            ]
            has_evidence = rag_retrieval.has_evidence and bool(results)
            message = (
                None
                if has_evidence
                else "No relevant evidence was found in the indexed knowledge base documents."
            )
            metadata = {
                "retrieved_count": rag_retrieval.retrieval.retrieved_chunks,
                "reranked_count": rag_retrieval.retrieval.reranked_chunks,
                "mode": "retrieval_only",
                **rag_retrieval.timings_ms,
            }
            answer = ""
            status_val = rag_retrieval.status.value
        else:
            rag_result = qs.query(clean_query)
            raw_results = getattr(rag_result, "results", None) or []
            results = [
                PolicyEvidenceItem(
                    text=item.text,
                    source=item.source,
                    chunk_id=item.chunk_id,
                    citation=item.citation,
                    source_reference=item.source_reference,
                    page_number=item.page_number,
                    page=item.page_number,
                )
                for item in raw_results
            ]
            sources = [
                PolicySourceCitation(
                    source=c.source,
                    page_number=c.page_number,
                    chunk_id=c.chunk_id,
                    source_reference=c.source_reference,
                )
                for c in rag_result.citations
            ]
            has_evidence = rag_result.status != QueryStatus.INSUFFICIENT_CONTEXT and (
                bool(results) or bool(sources) or bool((rag_result.answer or "").strip())
            )
            message = (
                "No relevant evidence was found in the indexed knowledge base documents."
                if rag_result.status == QueryStatus.INSUFFICIENT_CONTEXT
                else None
            )
            retrieval_summary = getattr(rag_result, "retrieval", None)
            timings = getattr(rag_result, "timings_ms", None) or {}
            metadata = {
                "retrieved_count": retrieval_summary.retrieved_chunks if retrieval_summary else 0,
                "reranked_count": retrieval_summary.reranked_chunks if retrieval_summary else 0,
                "mode": "full_rag",
                **timings,
            }
            answer = rag_result.answer
            status_val = rag_result.status.value

        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.info(
            "[%s] MCP tool search_policies completed in %.1fms (status=%s, has_evidence=%s, results=%d, citations=%d, sources=%s).",
            corr_id,
            elapsed_ms,
            status_val,
            has_evidence,
            len(results),
            len(sources),
            [(r.source, r.chunk_id) for r in results],
        )
        return SearchPoliciesResponse(
            success=True,
            has_evidence=has_evidence,
            query=clean_query,
            answer=answer,
            results=results,
            sources=sources,
            metadata=metadata,
            message=message,
        )
    except MCPToolError as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool search_policies failed in %.1fms (%s): %s",
            corr_id,
            elapsed_ms,
            exc.error_code,
            exc.message,
        )
        return SearchPoliciesResponse(
            success=False,
            error_code=exc.error_code,
            message=exc.message,
        )
    except PayLiteClientError as exc:
        code, safe_msg = sanitize_client_error(exc)
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool search_policies client/auth error in %.1fms (%s).",
            corr_id,
            elapsed_ms,
            code,
        )
        return SearchPoliciesResponse(
            success=False,
            error_code=code,
            message=safe_msg,
        )
    except QueryValidationError as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool search_policies validation error in %.1fms: %s",
            corr_id,
            elapsed_ms,
            exc,
        )
        return SearchPoliciesResponse(
            success=False,
            error_code="INVALID_INPUT",
            message=str(exc),
        )
    except (LLMError, RetrievalError, RerankerError, EmbeddingValidationError) as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.error(
            "[%s] MCP tool search_policies RAG error in %.1fms: %s",
            corr_id,
            elapsed_ms,
            exc,
        )
        return SearchPoliciesResponse(
            success=False,
            error_code="RAG_QUERY_FAILED",
            message="Policy search service is currently unavailable. Please try again later.",
        )
    except Exception as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.error(
            "[%s] Unexpected error in search_policies after %.1fms: %s",
            corr_id,
            elapsed_ms,
            type(exc).__name__,
        )
        return SearchPoliciesResponse(
            success=False,
            error_code="INTERNAL_ERROR",
            message="An unexpected error occurred while searching PayLite policies.",
        )
