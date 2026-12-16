"""Conversation history and pending refund state management for PayLite AI Agent."""

from abc import ABC, abstractmethod
from datetime import datetime, timezone
from decimal import Decimal
import threading
from uuid import UUID, uuid4

from pydantic import BaseModel, Field

from app.auth.auth_context import AuthContext
from app.clients.exceptions import MerchantAccessDeniedError, PayLiteClientError


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


class InvalidConversationError(PayLiteClientError):
    """Raised when a supplied conversation ID is not a valid UUID."""

    def __init__(self, detail: str = "Invalid conversation_id format.") -> None:
        super().__init__(
            detail,
            code="INVALID_CONVERSATION_ID",
            status_code=422,
            title="Invalid Conversation ID",
        )


class ConversationNotFoundError(PayLiteClientError):
    """Raised when a requested conversation ID does not exist."""

    def __init__(self, conversation_id: UUID | str) -> None:
        super().__init__(
            f"Conversation '{conversation_id}' was not found.",
            code="CONVERSATION_NOT_FOUND",
            status_code=404,
            title="Conversation Not Found",
        )


class ConversationMessage(BaseModel):
    """Single message turn recorded in a merchant conversation."""

    role: str
    content: str
    tool_name: str | None = None
    tool_status: str | None = None
    timestamp: datetime = Field(default_factory=_utc_now)


class PendingRefundState(BaseModel):
    """Trusted server-side pending refund state awaiting explicit merchant confirmation."""

    payment_id: UUID
    amount: Decimal
    currency: str
    refund_type: str
    confirmation_token: str
    expires_at: datetime
    merchant_id: UUID


class ConversationRecord(BaseModel):
    """Merchant-owned conversation history and pending confirmation state."""

    conversation_id: UUID
    merchant_id: UUID | None = None
    owner_user_id: UUID | None = None
    messages: list[ConversationMessage] = Field(default_factory=list)
    pending_refund: PendingRefundState | None = None
    created_at: datetime = Field(default_factory=_utc_now)
    updated_at: datetime = Field(default_factory=_utc_now)


class ConversationManager(ABC):
    """Replaceable conversation persistence interface scoped by merchant ownership."""

    @abstractmethod
    def get_or_create(
        self,
        conversation_id: UUID | str | None,
        auth: AuthContext,
    ) -> ConversationRecord:
        """Create a new conversation or retrieve an existing one owned by `auth.merchant_id`."""

    @abstractmethod
    def get_history(
        self,
        conversation_id: UUID | str,
        auth: AuthContext,
    ) -> ConversationRecord:
        """Fetch an existing conversation after verifying UUID format and merchant ownership."""

    @abstractmethod
    def append_messages(
        self,
        conversation_id: UUID,
        auth: AuthContext,
        messages: list[ConversationMessage],
    ) -> ConversationRecord:
        """Append messages to an owned conversation while enforcing `history_limit`."""

    @abstractmethod
    def set_pending_refund(
        self,
        conversation_id: UUID,
        auth: AuthContext,
        pending_refund: PendingRefundState | None,
    ) -> ConversationRecord:
        """Store or clear trusted server-side pending refund state."""


class InMemoryConversationManager(ConversationManager):
    """Thread-safe in-memory conversation store for single-process development."""

    def __init__(self, history_limit: int = 20) -> None:
        if history_limit <= 0:
            raise ValueError(f"history_limit must be positive, got {history_limit}.")
        self.history_limit = history_limit
        self._lock = threading.RLock()
        self._conversations: dict[UUID, ConversationRecord] = {}

    @staticmethod
    def _parse_conversation_id(conversation_id: UUID | str) -> UUID:
        if isinstance(conversation_id, UUID):
            return conversation_id
        if isinstance(conversation_id, str) and conversation_id.strip():
            try:
                return UUID(conversation_id.strip())
            except ValueError as exc:
                raise InvalidConversationError(
                    "conversation_id must be a valid UUID."
                ) from exc
        raise InvalidConversationError("conversation_id must be a valid UUID.")

    def _get_owned_locked(
        self,
        conversation_uuid: UUID,
        auth: AuthContext,
    ) -> ConversationRecord:
        record = self._conversations.get(conversation_uuid)
        if record is None:
            raise ConversationNotFoundError(conversation_uuid)
        if record.merchant_id is None:
            if auth.merchant_id is not None or (
                record.owner_user_id is not None and record.owner_user_id != auth.user_id
            ):
                raise MerchantAccessDeniedError(
                    "Access denied: conversation belongs to a different user."
                )
        elif auth.merchant_id is None or record.merchant_id != auth.merchant_id:
            raise MerchantAccessDeniedError(
                "Access denied: conversation belongs to a different merchant."
            )
        return record

    def get_or_create(
        self,
        conversation_id: UUID | str | None,
        auth: AuthContext,
    ) -> ConversationRecord:
        with self._lock:
            if conversation_id is None or (
                isinstance(conversation_id, str) and not conversation_id.strip()
            ):
                now = _utc_now()
                created = ConversationRecord(
                    conversation_id=uuid4(),
                    merchant_id=auth.merchant_id,
                    owner_user_id=auth.user_id,
                    created_at=now,
                    updated_at=now,
                )
                self._conversations[created.conversation_id] = created
                return created.model_copy(deep=True)

            conv_uuid = self._parse_conversation_id(conversation_id)
            record = self._get_owned_locked(conv_uuid, auth)
            return record.model_copy(deep=True)

    def get_history(
        self,
        conversation_id: UUID | str,
        auth: AuthContext,
    ) -> ConversationRecord:
        conv_uuid = self._parse_conversation_id(conversation_id)
        with self._lock:
            record = self._get_owned_locked(conv_uuid, auth)
            return record.model_copy(deep=True)

    def append_messages(
        self,
        conversation_id: UUID,
        auth: AuthContext,
        messages: list[ConversationMessage],
    ) -> ConversationRecord:
        with self._lock:
            record = self._get_owned_locked(conversation_id, auth)
            combined = list(record.messages) + list(messages)
            if len(combined) > self.history_limit:
                combined = combined[-self.history_limit :]
            updated = record.model_copy(
                update={
                    "messages": combined,
                    "updated_at": _utc_now(),
                }
            )
            self._conversations[conversation_id] = updated
            return updated.model_copy(deep=True)

    def set_pending_refund(
        self,
        conversation_id: UUID,
        auth: AuthContext,
        pending_refund: PendingRefundState | None,
    ) -> ConversationRecord:
        with self._lock:
            record = self._get_owned_locked(conversation_id, auth)
            updated = record.model_copy(
                update={
                    "pending_refund": pending_refund,
                    "updated_at": _utc_now(),
                }
            )
            self._conversations[conversation_id] = updated
            return updated.model_copy(deep=True)
