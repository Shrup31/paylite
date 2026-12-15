"""MCP tool: search_policies — answers policy questions via the existing RAG QueryService."""

import logging
import time

from app.auth.authorization import authorize_tool_execution
from app.clients.base import resolve_correlation_id
from app.clients.exceptions import PayLiteClientError
from app.llm.llm_client import LLMError
from app.mcp.dependencies import MCPDependencies
from app.mcp.errors import InvalidToolInputError, MCPToolError, sanitize_client_error
from app.mcp.schemas import PolicySourceCitation, SearchPoliciesResponse
from app.rag.embeddings import EmbeddingValidationError
from app.rag.query_processor import QueryValidationError
from app.rag.reranker import RerankerError
from app.rag.retriever import RetrievalError
from app.rag.schemas.query import QueryStatus

logger = logging.getLogger(__name__)


def execute_search_policies(query: str, deps: MCPDependencies) -> SearchPoliciesResponse:
    """Execute the `search_policies` tool using the shared RAG `QueryService`."""
    corr_id = resolve_correlation_id(None)
    start = time.perf_counter()

    try:
        auth = deps.auth_provider.get_current_auth_context()
        authorize_tool_execution(auth, "search_policies")

        if not isinstance(query, str) or not query.strip():
            raise InvalidToolInputError("Query must be a non-empty policy question.")

        rag_result = deps.get_query_service().query(query)
        sources = [
            PolicySourceCitation(
                source=c.source,
                page_number=c.page_number,
                chunk_id=c.chunk_id,
                source_reference=c.source_reference,
            )
            for c in rag_result.citations
        ]

        message = None
        if rag_result.status == QueryStatus.INSUFFICIENT_CONTEXT:
            message = "No relevant policy evidence was found in the indexed documents."

        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.info(
            "[%s] MCP tool search_policies completed in %.1fms (status=%s, citations=%d).",
            corr_id,
            elapsed_ms,
            rag_result.status.value,
            len(sources),
        )
        return SearchPoliciesResponse(
            success=True,
            answer=rag_result.answer,
            sources=sources,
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
