"""Single-use, short-lived confirmation token service for two-step refund execution."""

from abc import ABC, abstractmethod
from datetime import datetime, timedelta, timezone
from decimal import Decimal
import secrets
import threading
from typing import Callable, Literal
from uuid import UUID, uuid4

from pydantic import BaseModel

from app.clients.exceptions import MerchantAccessDeniedError
from app.mcp.errors import (
    ConfirmationMismatchError,
    ConfirmationTokenExpiredError,
    ConfirmationTokenUsedError,
    InvalidConfirmationTokenError,
)
from app.schemas.payment import quantize_money


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


class RefundConfirmationRecord(BaseModel):
    """Bound confirmation state authorizing a single refund execution."""

    token: str
    merchant_id: UUID
    payment_id: UUID
    amount: Decimal
    currency: str
    refund_type: Literal["FULL", "PARTIAL"]
    idempotency_key: str
    reason: str | None = None
    created_at: datetime
    expires_at: datetime
    used: bool = False
    used_at: datetime | None = None
    in_flight: bool = False


class RefundConfirmationService(ABC):
    """Replaceable confirmation service interface for money-moving refund operations."""

    @abstractmethod
    def issue_token(
        self,
        *,
        merchant_id: UUID,
        payment_id: UUID,
        amount: Decimal,
        currency: str,
        refund_type: Literal["FULL", "PARTIAL"],
        reason: str | None = None,
    ) -> RefundConfirmationRecord:
        """Issue a short-lived, single-use confirmation token bound to exact refund parameters."""

    @abstractmethod
    def validate_for_execution(
        self,
        *,
        token: str,
        merchant_id: UUID,
        payment_id: UUID,
        amount: Decimal | None = None,
    ) -> RefundConfirmationRecord:
        """Validate token authenticity, ownership, expiration, parameter match, and unused state."""

    @abstractmethod
    def mark_consumed(self, token: str) -> None:
        """Mark a confirmation token as permanently used after successful refund execution."""

    def release_execution(self, token: str) -> None:
        """Release an in-flight token reservation if refund execution fails transiently."""
        return None


class InMemoryRefundConfirmationService(RefundConfirmationService):
    """Thread-safe in-memory confirmation store for local single-process development.

    Limitation: Confirmation tokens are stored in process memory and are not shared across
    multiple worker processes or preserved across server restarts. Replace with a shared
    persistent/Redis store for multi-worker production deployments.
    """

    def __init__(
        self,
        ttl_seconds: int = 300,
        clock: Callable[[], datetime] | None = None,
    ) -> None:
        if ttl_seconds <= 0:
            raise ValueError(f"ttl_seconds must be positive, got {ttl_seconds}.")
        self.ttl_seconds = ttl_seconds
        self._clock = clock or _utc_now
        self._lock = threading.RLock()
        self._records: dict[str, RefundConfirmationRecord] = {}

    def issue_token(
        self,
        *,
        merchant_id: UUID,
        payment_id: UUID,
        amount: Decimal,
        currency: str,
        refund_type: Literal["FULL", "PARTIAL"],
        reason: str | None = None,
    ) -> RefundConfirmationRecord:
        now = self._clock()
        token = f"rfc_{secrets.token_urlsafe(24)}"
        record = RefundConfirmationRecord(
            token=token,
            merchant_id=merchant_id,
            payment_id=payment_id,
            amount=quantize_money(amount),
            currency=currency.strip().upper(),
            refund_type=refund_type,
            idempotency_key=f"mcp-refund-{uuid4()}",
            reason=reason,
            created_at=now,
            expires_at=now + timedelta(seconds=self.ttl_seconds),
            used=False,
        )
        with self._lock:
            self._records[token] = record
        return record

    def validate_for_execution(
        self,
        *,
        token: str,
        merchant_id: UUID,
        payment_id: UUID,
        amount: Decimal | None = None,
    ) -> RefundConfirmationRecord:
        if not isinstance(token, str) or not token.strip():
            raise InvalidConfirmationTokenError("Confirmation token must be a non-empty string.")

        clean_token = token.strip()
        with self._lock:
            record = self._records.get(clean_token)
            if record is None:
                raise InvalidConfirmationTokenError()

            if record.merchant_id != merchant_id:
                raise MerchantAccessDeniedError(
                    "Confirmation token does not belong to the requesting merchant."
                )

            if record.used or record.in_flight:
                raise ConfirmationTokenUsedError()

            if self._clock() >= record.expires_at:
                raise ConfirmationTokenExpiredError()

            if record.payment_id != payment_id:
                raise ConfirmationMismatchError(
                    "Confirmation token is bound to a different payment ID."
                )

            if amount is not None and quantize_money(amount) != record.amount:
                raise ConfirmationMismatchError(
                    "Confirmation token is bound to a different refund amount."
                )

            reserved = record.model_copy(update={"in_flight": True})
            self._records[clean_token] = reserved
            return reserved.model_copy()

    def mark_consumed(self, token: str) -> None:
        clean_token = token.strip()
        with self._lock:
            record = self._records.get(clean_token)
            if record is not None and not record.used:
                self._records[clean_token] = record.model_copy(
                    update={"used": True, "in_flight": False, "used_at": self._clock()}
                )

    def release_execution(self, token: str) -> None:
        clean_token = token.strip()
        with self._lock:
            record = self._records.get(clean_token)
            if record is not None and not record.used and record.in_flight:
                self._records[clean_token] = record.model_copy(
                    update={"in_flight": False}
                )
