"""Pydantic request and response schemas for the PayLite AI Chat API."""

from datetime import datetime
from uuid import UUID

from pydantic import BaseModel, Field, field_validator


class ChatRequest(BaseModel):
    """Incoming conversational merchant request."""

    message: str = Field(..., min_length=1, description="Merchant natural-language message.")
    conversation_id: str | None = Field(
        default=None,
        description="Optional existing conversation UUID to continue.",
    )

    @field_validator("message")
    @classmethod
    def _validate_non_empty_message(cls, value: str) -> str:
        if not value or not value.strip():
            raise ValueError("Message must not be empty or whitespace only.")
        return value.strip()


class ToolCallSummary(BaseModel):
    """Summary of an MCP tool invocation performed during an agent turn."""

    tool_name: str
    status: str


class ChatCitation(BaseModel):
    """Policy citation preserved from `search_policies` MCP tool results."""

    source: str
    page_number: int | None = None
    chunk_id: str
    source_reference: int = Field(ge=1)


class PendingRefundSummary(BaseModel):
    """Merchant-facing summary of a refund awaiting explicit confirmation."""

    payment_id: str
    amount: str
    currency: str
    refund_type: str
    expires_at: datetime


class ChatResponse(BaseModel):
    """Response returned by POST /api/v1/chat."""

    success: bool = True
    conversation_id: UUID
    message: str
    tool_calls: list[ToolCallSummary] = Field(default_factory=list)
    citations: list[ChatCitation] = Field(default_factory=list)
    pending_refund: PendingRefundSummary | None = None


class ChatHistoryMessage(BaseModel):
    """Single message entry stored in a merchant conversation."""

    role: str
    content: str
    tool_name: str | None = None
    tool_status: str | None = None
    timestamp: datetime


class ChatHistoryResponse(BaseModel):
    """Response returned by GET /api/v1/chat/history/{conversation_id}."""

    success: bool = True
    conversation_id: UUID
    merchant_id: UUID | None = None
    messages: list[ChatHistoryMessage] = Field(default_factory=list)
    has_pending_refund: bool = False
