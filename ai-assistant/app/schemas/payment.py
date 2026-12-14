"""Pydantic schemas for PayLite payment records and pagination."""

from datetime import datetime
from decimal import Decimal, ROUND_HALF_UP
from enum import Enum
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator

MONEY_QUANT = Decimal("0.01")


def quantize_money(value: Decimal | str | int) -> Decimal:
    """Parse and round a monetary value to two decimal places using HALF_UP."""
    if isinstance(value, float):
        raise TypeError("Floating-point values are not permitted for monetary amounts.")
    return Decimal(str(value)).quantize(MONEY_QUANT, rounding=ROUND_HALF_UP)


class PaymentStatus(str, Enum):
    """Payment lifecycle statuses aligned with PayLite Module 2."""

    CREATED = "CREATED"
    AUTHORIZED = "AUTHORIZED"
    CAPTURED = "CAPTURED"
    FAILED = "FAILED"
    CANCELLED = "CANCELLED"
    PARTIALLY_REFUNDED = "PARTIALLY_REFUNDED"
    REFUNDED = "REFUNDED"


class PaymentRecord(BaseModel):
    """Normalized payment record returned by PaymentClient."""

    model_config = ConfigDict(use_enum_values=False)

    payment_id: UUID
    merchant_id: UUID
    amount: Decimal
    currency: str = Field(..., min_length=3, max_length=3)
    payment_method: str
    status: PaymentStatus
    merchant_reference: str
    decline_code: str | None = None
    card_last_four: str | None = Field(default=None, min_length=4, max_length=4)
    platform_fee: Decimal = Decimal("0.00")
    created_at: datetime
    updated_at: datetime

    @field_validator("amount", "platform_fee", mode="before")
    @classmethod
    def _validate_money(cls, value: Decimal | str | int) -> Decimal:
        return quantize_money(value)

    @field_validator("currency")
    @classmethod
    def _normalize_currency(cls, value: str) -> str:
        return value.strip().upper()


class PaginatedPayments(BaseModel):
    """Paginated list of merchant payments with pagination metadata."""

    items: list[PaymentRecord] = Field(default_factory=list)
    page: int = Field(ge=1)
    limit: int = Field(ge=1)
    total_items: int = Field(ge=0)
    total_pages: int = Field(ge=0)
