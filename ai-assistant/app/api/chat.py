"""Merchant chat and history. The application factory binds authentication."""

import logging

from fastapi import APIRouter, Depends, HTTPException, Request, status

from app.agent.conversation_manager import (
    ConversationNotFoundError,
    InvalidConversationError,
)
from app.auth.auth_context import (
    AuthContext,
    AuthenticationRequiredError,
    PermissionDeniedError,
)
from app.auth.dependencies import get_current_auth_context
from app.clients.exceptions import (
    DownstreamBadResponseError,
    DownstreamServiceUnavailableError,
    DownstreamTimeoutError,
    MerchantAccessDeniedError,
)
from app.llm.llm_client import (
    LLMConnectionError,
    LLMError,
    LLMModelNotFoundError,
    LLMResponseError,
    LLMTimeoutError,
)
from app.mcp.client import (
    MCPClientError,
    MCPConnectionError,
    MCPToolDiscoveryError,
    MCPToolExecutionError,
    MCPUnknownToolError,
)
from app.schemas.chat import ChatHistoryResponse, ChatRequest, ChatResponse
from app.services.chat_service import ChatService

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/v1/chat", tags=["Chat"])


def get_chat_service(request: Request) -> ChatService:
    """Resolve the initialized `ChatService` from application state."""
    service = getattr(request.app.state, "chat_service", None)
    if service is None:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Chat service is not initialized.",
        )
    return service


@router.post(
    "",
    response_model=ChatResponse,
    summary="Send a natural-language message to the PayLite AI Assistant",
)
async def chat(
    payload: ChatRequest,
    current_auth: AuthContext = Depends(get_current_auth_context),
    service: ChatService = Depends(get_chat_service),
) -> ChatResponse:
    """Execute an authenticated merchant conversational turn with MCP tool orchestration."""
    try:
        return await service.process_message(payload, auth=current_auth)
    except AuthenticationRequiredError as exc:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail=exc.detail,
            headers={"WWW-Authenticate": "Bearer"},
        ) from exc
    except InvalidConversationError as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail=exc.detail,
        ) from exc
    except ConversationNotFoundError as exc:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail=exc.detail,
        ) from exc
    except (MerchantAccessDeniedError, PermissionDeniedError) as exc:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail=exc.detail,
        ) from exc
    except (LLMConnectionError, LLMModelNotFoundError) as exc:
        logger.error("LLM unavailable during chat turn: %s", exc, exc_info=True)
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="AI language model service is currently unavailable.",
        ) from exc
    except DownstreamServiceUnavailableError as exc:
        logger.error("Downstream PayLite service unavailable during chat turn: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Downstream PayLite service is temporarily unavailable.",
        ) from exc
    except (LLMTimeoutError, DownstreamTimeoutError) as exc:
        logger.error("Timeout during chat turn: %s", exc, exc_info=True)
        raise HTTPException(
            status_code=status.HTTP_504_GATEWAY_TIMEOUT,
            detail="Upstream service timed out. Please try again.",
        ) from exc
    except DownstreamBadResponseError as exc:
        logger.error("Invalid downstream response during chat turn: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Downstream PayLite service returned an unexpected response.",
        ) from exc
    except (LLMResponseError, LLMError) as exc:
        logger.error("LLM error during chat turn: %s", exc, exc_info=True)
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="AI language model returned an invalid response.",
        ) from exc
    except MCPConnectionError as exc:
        logger.error("MCP server unavailable during chat turn: %s", exc, exc_info=True)
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="PayLite tool service is currently unavailable.",
        ) from exc
    except (
        MCPToolDiscoveryError,
        MCPToolExecutionError,
        MCPUnknownToolError,
        MCPClientError,
    ) as exc:
        logger.error("MCP execution error during chat turn: %s", exc, exc_info=True)
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="PayLite tool service encountered an execution error.",
        ) from exc
    except Exception as exc:
        logger.exception("Unhandled error during chat turn: %s", type(exc).__name__)
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail="An unexpected error occurred while processing the chat request.",
        ) from exc


@router.get(
    "/history/{conversation_id}",
    response_model=ChatHistoryResponse,
    summary="Retrieve conversation history for the authenticated merchant",
)
def get_chat_history(
    conversation_id: str,
    current_auth: AuthContext = Depends(get_current_auth_context),
    service: ChatService = Depends(get_chat_service),
) -> ChatHistoryResponse:
    """Fetch bounded conversation history after verifying caller ownership."""
    try:
        return service.get_history(conversation_id, auth=current_auth)
    except AuthenticationRequiredError as exc:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail=exc.detail,
            headers={"WWW-Authenticate": "Bearer"},
        ) from exc
    except InvalidConversationError as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail=exc.detail,
        ) from exc
    except ConversationNotFoundError as exc:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail=exc.detail,
        ) from exc
    except MerchantAccessDeniedError as exc:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail=exc.detail,
        ) from exc
