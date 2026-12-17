"""Chat orchestration service connecting AuthContext, conversations, and PayLiteAgent."""

import logging
import time

from app.agent.agent import PayLiteAgent
from app.agent.conversation_manager import ConversationManager
from app.auth.auth_context import (
    AuthContext,
    AuthContextProvider,
    AuthenticationRequiredError,
    MerchantScopeError,
    PermissionDeniedError,
    RequestScopedAuthContextProvider,
    request_auth_scope,
)
from app.clients.exceptions import (
    DownstreamBadResponseError,
    DownstreamServiceUnavailableError,
    DownstreamTimeoutError,
    MerchantAccessDeniedError,
)
from app.llm.llm_client import LLMResponseError
from app.schemas.chat import (
    ChatHistoryMessage,
    ChatHistoryResponse,
    ChatRequest,
    ChatResponse,
)

logger = logging.getLogger(__name__)


class ChatService:
    """Coordinates merchant-scoped chat turns and conversation history retrieval."""

    def __init__(
        self,
        *,
        agent: PayLiteAgent,
        conversation_manager: ConversationManager,
        auth_provider: AuthContextProvider | None = None,
    ) -> None:
        self.agent = agent
        self.conversation_manager = conversation_manager
        self.auth_provider = auth_provider or RequestScopedAuthContextProvider()

    async def process_message(
        self,
        request: ChatRequest,
        *,
        auth: AuthContext | None = None,
    ) -> ChatResponse:
        """Process a merchant chat turn using the trusted AuthContext and PayLiteAgent."""
        start = time.perf_counter()
        resolved_auth = auth or self.auth_provider.get_current_auth_context()
        conversation = self.conversation_manager.get_or_create(
            request.conversation_id,
            resolved_auth,
        )

        logger.info(
            "Processing chat message for user=%s merchant=%s role=%s conversation=%s.",
            resolved_auth.user_id,
            resolved_auth.merchant_id,
            resolved_auth.role,
            conversation.conversation_id,
        )
        with request_auth_scope(resolved_auth):
            result = await self.agent.run(
                user_message=request.message,
                conversation=conversation,
                auth=resolved_auth,
            )
        total_ms = (time.perf_counter() - start) * 1000.0

        logger.info(
            "Completed chat request in %.1fms (conversation=%s, success=%s, tools=%d, citations=%d, error_code=%s).",
            total_ms,
            conversation.conversation_id,
            result.success,
            len(result.tool_calls),
            len(result.citations),
            result.error_code,
        )

        self._raise_if_denied_or_downstream_fault(result.error_code, result.message)

        if not result.success and result.error_code == "FINAL_RESPONSE_GENERATION_FAILED":
            raise LLMResponseError("AI agent could not generate a valid final response.")

        return ChatResponse(
            success=result.success,
            conversation_id=conversation.conversation_id,
            message=result.message,
            tool_calls=result.tool_calls,
            citations=result.citations,
            pending_refund=result.pending_refund,
        )

    def get_history(
        self,
        conversation_id: str,
        *,
        auth: AuthContext | None = None,
    ) -> ChatHistoryResponse:
        """Return bounded conversation history owned by the authenticated caller."""
        resolved_auth = auth or self.auth_provider.get_current_auth_context()
        record = self.conversation_manager.get_history(conversation_id, resolved_auth)
        return ChatHistoryResponse(
            success=True,
            conversation_id=record.conversation_id,
            merchant_id=record.merchant_id,
            messages=[
                ChatHistoryMessage(
                    role=msg.role,
                    content=msg.content,
                    tool_name=msg.tool_name,
                    tool_status=msg.tool_status,
                    timestamp=msg.timestamp,
                )
                for msg in record.messages
            ],
            has_pending_refund=record.pending_refund is not None,
        )

    @staticmethod
    def _raise_if_denied_or_downstream_fault(
        error_code: str | None,
        message: str,
    ) -> None:
        if error_code == "AUTHENTICATION_REQUIRED":
            raise AuthenticationRequiredError(message)
        if error_code == "PERMISSION_DENIED":
            exc = PermissionDeniedError("REQUIRED_PERMISSION")
            exc.detail = message or exc.detail
            raise exc
        if error_code == "MERCHANT_SCOPE_REQUIRED":
            raise MerchantScopeError(message)
        if error_code == "MERCHANT_ACCESS_DENIED":
            raise MerchantAccessDeniedError(message)
        if error_code == "DOWNSTREAM_TIMEOUT":
            raise DownstreamTimeoutError(message)
        if error_code == "DOWNSTREAM_UNAVAILABLE":
            raise DownstreamServiceUnavailableError(message)
        if error_code == "DOWNSTREAM_INVALID_RESPONSE":
            raise DownstreamBadResponseError(message)
