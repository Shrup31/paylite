"""FastAPI router for the PayLite RAG policy query endpoint."""

import logging

from fastapi import APIRouter, Depends, HTTPException, Request, status

from app.auth.auth_context import AuthContext
from app.auth.dependencies import get_current_auth_context

from app.llm.llm_client import (
    LLMConnectionError,
    LLMError,
    LLMModelNotFoundError,
    LLMResponseError,
    LLMTimeoutError,
)
from app.rag.embeddings import EmbeddingValidationError
from app.rag.query_processor import QueryValidationError
from app.rag.query_service import QueryService
from app.rag.reranker import RerankerError
from app.rag.retriever import RetrievalError
from app.rag.schemas.query import RAGQueryRequest, RAGQueryResponse, RAGRetrievalResult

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


@router.post(
    "/query",
    response_model=RAGQueryResponse,
    summary="Query PayLite policy documents using dense RAG",
)
def query_policies(
    payload: RAGQueryRequest,
    service: QueryService = Depends(get_query_service),
) -> RAGQueryResponse:
    """Answer a merchant question grounded in indexed PayLite policy documents."""
    try:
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
