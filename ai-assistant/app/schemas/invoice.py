"""Pydantic schemas for PayLite Module 4 merchant invoices."""

from datetime import date, datetime
from decimal import Decimal
from enum import Enum
from uuid import UUID

from pydantic import BaseModel, Field, field_validator

from app.schemas.payment import quantize_money


class InvoiceStatus(str, Enum):
    """Invoice lifecycle statuses aligned with PayLite Module 4."""

    DRAFT = "DRAFT"
    SENT = "SENT"
    PAID = "PAID"
    OVERDUE = "OVERDUE"
    CANCELLED = "CANCELLED"


class InvoiceItem(BaseModel):
    """Individual line item on a merchant invoice."""

    description: str
    quantity: int = Field(..., ge=1)
    unit_price: Decimal
    line_total: Decimal

    @field_validator("unit_price", "line_total", mode="before")
    @classmethod
    def _validate_money(cls, value: Decimal | str | int) -> Decimal:
        return quantize_money(value)


class InvoiceRecord(BaseModel):
    """Merchant invoice record returned by InvoiceClient."""

    invoice_id: UUID
    merchant_id: UUID
    invoice_number: str
    customer_name: str
    customer_email: str
    currency: str = Field(..., min_length=3, max_length=3)
    items: list[InvoiceItem] = Field(default_factory=list)
    subtotal: Decimal
    tax_amount: Decimal
    total_amount: Decimal
    status: InvoiceStatus
    due_date: date | datetime
    payment_id: UUID | None = None
    created_at: datetime

    @field_validator("subtotal", "tax_amount", "total_amount", mode="before")
    @classmethod
    def _validate_money(cls, value: Decimal | str | int) -> Decimal:
        return quantize_money(value)

    @field_validator("currency")
    @classmethod
    def _normalize_currency(cls, value: str) -> str:
        return value.strip().upper()


class PaginatedInvoices(BaseModel):
    """Paginated list of merchant invoices."""

    items: list[InvoiceRecord] = Field(default_factory=list)
    page: int = Field(ge=1)
    limit: int = Field(ge=1)
    total_items: int = Field(ge=0)
    total_pages: int = Field(ge=0)
