"""Pydantic schemas for PayLite Module 3 wallet balances and ledger transactions."""

from datetime import datetime
from decimal import Decimal
from enum import Enum
from uuid import UUID

from pydantic import BaseModel, Field, field_validator

from app.schemas.payment import quantize_money


class LedgerTransactionType(str, Enum):
    """Ledger transaction types exposed to AI Assistant."""

    CAPTURE = "CAPTURE"
    REFUND = "REFUND"
    PAYOUT = "PAYOUT"


class MerchantBalance(BaseModel):
    """Merchant wallet balance for a single currency account."""

    merchant_id: UUID
    account_id: UUID
    currency: str = Field(..., min_length=3, max_length=3)
    available_balance: Decimal
    updated_at: datetime

    @field_validator("available_balance", mode="before")
    @classmethod
    def _validate_money(cls, value: Decimal | str | int) -> Decimal:
        return quantize_money(value)

    @field_validator("currency")
    @classmethod
    def _normalize_currency(cls, value: str) -> str:
        return value.strip().upper()


class LedgerTransaction(BaseModel):
    """Read-only ledger transaction entry belonging to a merchant."""

    transaction_id: UUID
    merchant_id: UUID
    reference_id: UUID | str | None = None
    transaction_type: LedgerTransactionType
    amount: Decimal
    currency: str = Field(..., min_length=3, max_length=3)
    debit: Decimal
    credit: Decimal
    description: str
    created_at: datetime

    @field_validator("amount", "debit", "credit", mode="before")
    @classmethod
    def _validate_money(cls, value: Decimal | str | int) -> Decimal:
        return quantize_money(value)

    @field_validator("currency")
    @classmethod
    def _normalize_currency(cls, value: str) -> str:
        return value.strip().upper()


class PaginatedLedgerTransactions(BaseModel):
    """Paginated list of ledger transactions."""

    items: list[LedgerTransaction] = Field(default_factory=list)
    page: int = Field(ge=1)
    limit: int = Field(ge=1)
    total_items: int = Field(ge=0)
    total_pages: int = Field(ge=0)
