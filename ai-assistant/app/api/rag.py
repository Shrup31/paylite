"""FastAPI router for the PayLite RAG policy query endpoint."""

import logging
import time
from typing import Any, Sequence

from fastapi import APIRouter, Depends, HTTPException, Request, status

from app.agent.prompt_templates import build_agent_messages
from app.agent.tool_selector import (
    AgentDecision,
    ToolSelector,
    normalize_search_query,
)
from app.auth.auth_context import AuthContext
from app.auth.dependencies import get_current_auth_context

from app.llm.llm_client import (
    LLMConnectionError,
    LLMError,
    LLMModelNotFoundError,
    LLMResponseError,
    LLMTimeoutError,
)
from app.mcp.client import DiscoveredTool
from app.rag.citation_handler import CitationHandler
from app.rag.embeddings import EmbeddingValidationError
from app.rag.query_processor import QueryValidationError
from app.rag.query_service import INSUFFICIENT_CONTEXT_ANSWER, QueryService
from app.rag.reranker import RerankerError
from app.rag.retriever import RetrievalError
from app.rag.schemas.query import (
    Citation,
    QueryStatus,
    RAGQueryRequest,
    RAGQueryResponse,
    RAGRetrievalResult,
)

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/v1/rag", tags=["RAG"])


def get_query_service(request: Request) -> QueryService:
    """Resolve the initialized `QueryService` from application state."""
    service = getattr(request.app.state, "query_service", None)
    if service is None:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="RAG query service is not initialized.",
        )
    return service


def _validate_evidence_citations(
    cited_sources: Sequence[Any],
    available_citations: Sequence[Citation],
) -> list[Citation]:
    """Validate and deduplicate LLM-cited source IDs against retrieved evidence."""
    if not cited_sources or not available_citations:
        return []

    by_ref = {c.source_reference: c for c in available_citations}
    validated: list[Citation] = []
    seen_refs: set[int] = set()
    seen_chunks: set[tuple[str, int | None, str]] = set()

    for raw_ref in cited_sources:
        ref_id = CitationHandler._parse_ref_id(raw_ref)
        if ref_id is None or ref_id in seen_refs:
            continue
        cit = by_ref.get(ref_id)
        if cit is None:
            continue
        dedup_key = (cit.source, cit.page_number, cit.chunk_id)
        if dedup_key in seen_chunks:
            continue
        seen_refs.add(ref_id)
        seen_chunks.add(dedup_key)
        validated.append(cit)

    return validated


def _resolve_tools_description(request: Request | None) -> str:
    """Format registered MCP tools identically to `PayLiteAgent` when available."""
    mcp_server = getattr(request.app.state, "mcp_server", None) if request is not None else None
    tool_manager = getattr(mcp_server, "_tool_manager", None) if mcp_server is not None else None
    if tool_manager is not None and callable(getattr(tool_manager, "list_tools", None)):
        discovered = [
            DiscoveredTool(
                name=t.name,
                description=t.description or "",
                input_schema=dict(getattr(t, "parameters", None) or {}),
            )
            for t in tool_manager.list_tools()
        ]
        if discovered:
            return ToolSelector.format_tools_for_prompt(discovered)

    return ToolSelector.format_tools_for_prompt(
        [
            DiscoveredTool(
                name="search_policies",
                description=(
                    "Search all indexed knowledge base documents (including PayLite policies "
                    "and any other uploaded or indexed reference documents across any domain) "
                    "using the grounded RAG pipeline and return relevant passages or an answer "
                    "with validated source citations."
                ),
                input_schema={
                    "type": "object",
                    "properties": {"query": {"type": "string"}},
                    "required": ["query"],
                },
            )
        ]
    )


def _query_via_agent_rag_pipeline(
    question: str,
    service: QueryService,
    *,
    tools_description: str,
) -> RAGQueryResponse:
    """Reuse `QueryService.retrieve_evidence` and `/api/v1/chat` Step 1 synthesis."""
    display_question = " ".join(question.split()).strip()
    retrieval_query = normalize_search_query(question) or display_question
    retrieval_res = service.retrieve_evidence(retrieval_query)
    timings = dict(retrieval_res.timings_ms)

    if not retrieval_res.has_evidence or not retrieval_res.results:
        timings["llm_ms"] = 0.0
        timings.setdefault("total_ms", 0.0)
        return RAGQueryResponse(
            question=display_question or retrieval_res.question,
            answer=INSUFFICIENT_CONTEXT_ANSWER,
            citations=[],
            results=[],
            retrieval=retrieval_res.retrieval,
            status=QueryStatus.INSUFFICIENT_CONTEXT,
            timings_ms=timings,
        )

    compact_results = [
        {
            "source_reference": item.source_reference,
            "citation": item.citation,
            "source": item.source,
            "page": item.page_number,
            "text": item.text,
        }
        for item in retrieval_res.results
    ]
    observation = {
        "tool_call_id": "call_1",
        "tool_name": "search_policies",
        "arguments": {"query": retrieval_query},
        "success": True,
        "error_code": None,
        "data": {
            "success": True,
            "has_evidence": True,
            "query": retrieval_query,
            "results": compact_results,
        },
        "message": None,
    }
    synthesis_question = display_question or retrieval_res.question
    messages = build_agent_messages(
        user_message=synthesis_question,
        tools_description=tools_description,
        history=(),
        tool_observations=[observation],
        pending_refund=None,
        max_history_messages=0,
    )

    t_llm = time.perf_counter()
    decision = service.llm_client.chat_structured(messages, AgentDecision)
    llm_ms = round((time.perf_counter() - t_llm) * 1000.0, 2)

    if getattr(decision, "action", None) != "final_response":
        raise LLMResponseError(
            f"AI answer generation returned unexpected action '{getattr(decision, 'action', None)}'."
        )

    answer_text = (getattr(decision, "response", None) or "").strip()
    if not answer_text:
        raise LLMResponseError("AI answer generation returned an empty response.")

    citations = _validate_evidence_citations(
        getattr(decision, "cited_sources", []) or [],
        retrieval_res.citations,
    )

    retrieval_total = float(timings.get("total_ms", 0.0))
    timings["llm_ms"] = llm_ms
    timings["total_ms"] = round(retrieval_total + llm_ms, 2)

    return RAGQueryResponse(
        question=synthesis_question,
        answer=answer_text,
        citations=citations,
        results=retrieval_res.results,
        retrieval=retrieval_res.retrieval,
        status=QueryStatus.SUCCESS,
        timings_ms=timings,
    )


@router.post(
    "/query",
    response_model=RAGQueryResponse,
    summary="Query PayLite policy documents using dense RAG",
)
def query_policies(
    request: Request,
    payload: RAGQueryRequest,
    service: QueryService = Depends(get_query_service),
) -> RAGQueryResponse:
    """Answer a question grounded in indexed knowledge-base documents."""
    try:
        if hasattr(service, "retrieve_evidence") and hasattr(service, "llm_client"):
            return _query_via_agent_rag_pipeline(
                payload.question,
                service,
                tools_description=_resolve_tools_description(request),
            )
        return service.query(payload.question)
    except QueryValidationError as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail=str(exc),
        ) from exc
    except (LLMConnectionError, LLMModelNotFoundError) as exc:
        logger.error("LLM service unavailable during RAG query: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="AI answer generation service is currently unavailable.",
        ) from exc
    except LLMTimeoutError as exc:
        logger.error("LLM timeout during RAG query: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_504_GATEWAY_TIMEOUT,
            detail="AI answer generation timed out. Please try again.",
        ) from exc
    except (LLMResponseError, LLMError) as exc:
        logger.error("LLM generation error during RAG query: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="AI answer generation returned an invalid response.",
        ) from exc
    except (RetrievalError, RerankerError, EmbeddingValidationError) as exc:
        logger.error("Retrieval pipeline error during RAG query: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Policy retrieval pipeline encountered an error.",
        ) from exc


@router.post("/search", response_model=RAGRetrievalResult)
def search_policies(
    payload: RAGQueryRequest,
    _: AuthContext = Depends(get_current_auth_context),
    service: QueryService = Depends(get_query_service),
) -> RAGRetrievalResult:
    """Return source excerpts even when the language model is offline."""
    try:
        return service.retrieve_evidence(payload.question)
    except QueryValidationError as exc:
        raise HTTPException(422, str(exc)) from exc
    except (EmbeddingValidationError, RetrievalError, RerankerError) as exc:
        raise HTTPException(503, "Policy search is unavailable.") from exc
