"""Pydantic input/output schemas for PayLite MCP tools."""

from typing import Any

from pydantic import BaseModel, Field


class PolicySourceCitation(BaseModel):
    """Sanitized policy source citation returned by `search_policies`."""

    source: str
    page_number: int | None = None
    chunk_id: str
    source_reference: int = Field(ge=1)


class PolicyEvidenceItem(BaseModel):
    """Retrieved policy passage with source, chunk, and citation metadata."""

    text: str
    source: str
    chunk_id: str
    citation: str
    source_reference: int = Field(ge=1)
    page_number: int | None = None
    page: int | None = None


class SearchPoliciesResponse(BaseModel):
    """Structured result returned by the `search_policies` MCP tool."""

    success: bool
    has_evidence: bool = False
    query: str = ""
    answer: str = ""
    results: list[PolicyEvidenceItem] = Field(default_factory=list)
    sources: list[PolicySourceCitation] = Field(default_factory=list)
    metadata: dict[str, Any] = Field(default_factory=dict)
    message: str | None = None
    error_code: str | None = None


class PaymentStatusToolResponse(BaseModel):
    """Structured result returned by the `get_payment_status` MCP tool."""

    success: bool
    payment_id: str | None = None
    status: str | None = None
    amount: str | None = None
    currency: str | None = None
    payment_method: str | None = None
    merchant_reference: str | None = None
    decline_code: str | None = None
    masked_card: str | None = None
    platform_fee: str | None = None
    already_refunded_amount: str | None = None
    remaining_refundable_amount: str | None = None
    created_at: str | None = None
    updated_at: str | None = None
    message: str | None = None
    error_code: str | None = None


class PaymentSummaryItem(BaseModel):
    """Masked, merchant-scoped payment summary item for list responses."""

    payment_id: str
    status: str
    amount: str
    currency: str
    payment_method: str
    merchant_reference: str
    decline_code: str | None = None
    masked_card: str | None = None
    created_at: str


class ListRecentPaymentsResponse(BaseModel):
    """Structured result returned by the `list_recent_payments` MCP tool."""

    success: bool
    payments: list[PaymentSummaryItem] = Field(default_factory=list)
    total: int = 0
    limit: int
    offset: int
    message: str | None = None
    error_code: str | None = None


class GetBalanceResponse(BaseModel):
    """Structured result returned by the `get_balance` MCP tool."""

    success: bool
    merchant_id: str | None = None
    account_id: str | None = None
    balance: str | None = None
    currency: str | None = None
    updated_at: str | None = None
    message: str | None = None
    error_code: str | None = None


class CreateRefundResponse(BaseModel):
    """Structured two-step result returned by the `create_refund` MCP tool."""

    success: bool
    status: str
    payment_id: str | None = None
    refund_id: str | None = None
    amount: str | None = None
    currency: str | None = None
    refund_type: str | None = None
    remaining_refundable_amount: str | None = None
    confirmation_token: str | None = None
    expires_at: str | None = None
    idempotency_key: str | None = None
    created_at: str | None = None
    message: str
    error_code: str | None = None
