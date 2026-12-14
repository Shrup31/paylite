"""Unit tests for InMemoryConversationManager ownership, limits, and pending state."""

from datetime import datetime, timedelta, timezone
from decimal import Decimal
from uuid import UUID

import pytest

from app.agent.conversation_manager import (
    ConversationMessage,
    ConversationNotFoundError,
    InMemoryConversationManager,
    InvalidConversationError,
    PendingRefundState,
)
from app.clients.exceptions import MerchantAccessDeniedError
from tests.mcp_helpers import MERCHANT_1_ID, MERCHANT_2_ID, make_auth_context


def test_conversation_creation_continuation_and_isolation() -> None:
    manager = InMemoryConversationManager(history_limit=4)
    auth1 = make_auth_context(MERCHANT_1_ID)
    auth2 = make_auth_context(MERCHANT_2_ID)

    conv_a = manager.get_or_create(None, auth1)
    conv_b = manager.get_or_create(None, auth1)
    assert conv_a.conversation_id != conv_b.conversation_id

    manager.append_messages(
        conv_a.conversation_id,
        auth1,
        [
            ConversationMessage(role="user", content="Hi"),
            ConversationMessage(role="assistant", content="Hello!"),
        ],
    )
    continued = manager.get_or_create(str(conv_a.conversation_id), auth1)
    assert len(continued.messages) == 2
    assert len(manager.get_history(conv_b.conversation_id, auth1).messages) == 0

    # Merchant 2 cannot access or continue Merchant 1's conversation.
    with pytest.raises(MerchantAccessDeniedError):
        manager.get_history(conv_a.conversation_id, auth2)
    with pytest.raises(MerchantAccessDeniedError):
        manager.get_or_create(conv_a.conversation_id, auth2)


def test_conversation_invalid_and_missing_ids() -> None:
    manager = InMemoryConversationManager()
    auth1 = make_auth_context(MERCHANT_1_ID)

    with pytest.raises(InvalidConversationError):
        manager.get_history("not-a-uuid", auth1)

    with pytest.raises(ConversationNotFoundError):
        manager.get_history(UUID("00000000-0000-4000-8000-000000000999"), auth1)


def test_conversation_history_limit_and_pending_refund_state() -> None:
    manager = InMemoryConversationManager(history_limit=3)
    auth1 = make_auth_context(MERCHANT_1_ID)
    conv = manager.get_or_create(None, auth1)

    msgs = [ConversationMessage(role="user", content=f"msg-{i}") for i in range(5)]
    updated = manager.append_messages(conv.conversation_id, auth1, msgs)
    assert [m.content for m in updated.messages] == ["msg-2", "msg-3", "msg-4"]

    pending = PendingRefundState(
        payment_id=UUID("a1000000-0000-4000-8000-000000000001"),
        amount=Decimal("500.00"),
        currency="INR",
        refund_type="PARTIAL",
        confirmation_token="rfc_tok_123",
        expires_at=datetime.now(timezone.utc) + timedelta(minutes=5),
        merchant_id=MERCHANT_1_ID,
    )
    with_pending = manager.set_pending_refund(conv.conversation_id, auth1, pending)
    assert with_pending.pending_refund is not None
    assert with_pending.pending_refund.confirmation_token == "rfc_tok_123"
