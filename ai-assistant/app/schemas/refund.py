"""Pydantic schemas for PayLite refund simulation."""

from datetime import datetime
from decimal import Decimal
from enum import Enum
from uuid import UUID

from pydantic import BaseModel, Field, field_validator

from app.schemas.payment import quantize_money


class RefundStatus(str, Enum):
    """Refund lifecycle statuses."""

    PENDING = "PENDING"
    PROCESSED = "PROCESSED"
    FAILED = "FAILED"


class RefundRecord(BaseModel):
    """Simulated or API-returned refund transaction record."""

    refund_id: UUID
    payment_id: UUID
    merchant_id: UUID
    amount: Decimal
    currency: str = Field(..., min_length=3, max_length=3)
    status: RefundStatus
    idempotency_key: str = Field(..., min_length=1, max_length=100)
    reason: str | None = None
    created_at: datetime

    @field_validator("amount", mode="before")
    @classmethod
    def _validate_money(cls, value: Decimal | str | int) -> Decimal:
        return quantize_money(value)

    @field_validator("currency")
    @classmethod
    def _normalize_currency(cls, value: str) -> str:
        return value.strip().upper()
