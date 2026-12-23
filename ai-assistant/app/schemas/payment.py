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


def format_currency_amount(
    amount: Decimal,
    currency: str,
    *,
    always_two_decimals: bool = False,
) -> str:
    """Format a monetary Decimal into a clean merchant-facing currency string."""
    quantized = quantize_money(amount)
    if not always_two_decimals and quantized == quantized.to_integral_value():
        num_str = f"{int(quantized):,}"
    else:
        num_str = f"{quantized:,.2f}"

    cur = (currency or "").strip().upper()
    if cur == "INR":
        return f"₹{num_str}"
    if cur == "USD":
        return f"${num_str}"
    return f"{num_str} {cur}" if cur else num_str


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
    remaining_refundable_amount: Decimal | None = None
    created_at: datetime
    updated_at: datetime

    @field_validator("amount", "platform_fee", mode="before")
    @classmethod
    def _validate_money(cls, value: Decimal | str | int) -> Decimal:
        return quantize_money(value)

    @field_validator("remaining_refundable_amount", mode="before")
    @classmethod
    def _validate_optional_money(cls, value: Decimal | str | int | None) -> Decimal | None:
        if value is None:
            return None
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


class PaymentRefundSummary(BaseModel):
    """Authoritative payment refundability and remaining refundable calculation."""

    payment: PaymentRecord
    refundable_base_amount: Decimal
    already_refunded_amount: Decimal
    remaining_refundable_amount: Decimal
    is_refund_eligible: bool
