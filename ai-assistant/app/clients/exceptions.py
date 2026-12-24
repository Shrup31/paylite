"""RFC 7807 aligned client exception hierarchy for PayLite backend adapters."""

from typing import Any


class PayLiteClientError(Exception):
    """Base exception carrying stable RFC 7807 Problem Details metadata."""

    def __init__(
        self,
        detail: str,
        *,
        code: str = "PAYLITE_CLIENT_ERROR",
        status_code: int = 500,
        title: str = "PayLite Client Error",
        correlation_id: str | None = None,
    ) -> None:
        super().__init__(detail)
        self.detail = detail
        self.code = code
        self.status_code = status_code
        self.title = title
        self.correlation_id = correlation_id

    def to_problem_detail(self) -> dict[str, Any]:
        """Serialize exception into an RFC 7807 Problem Details dictionary."""
        payload: dict[str, Any] = {
            "type": "about:blank",
            "title": self.title,
            "status": self.status_code,
            "detail": self.detail,
            "code": self.code,
        }
        if self.correlation_id:
            payload["correlationId"] = self.correlation_id
        return payload


class PaymentNotFoundError(PayLiteClientError):
    """Raised when a payment ID does not exist."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="PAYMENT_NOT_FOUND",
            status_code=404,
            title="Payment Not Found",
            correlation_id=correlation_id,
        )


class LedgerAccountNotFoundError(PayLiteClientError):
    """Raised when no ledger account exists for the merchant and currency."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="LEDGER_ACCOUNT_NOT_FOUND",
            status_code=404,
            title="Ledger Account Not Found",
            correlation_id=correlation_id,
        )


class InvoiceNotFoundError(PayLiteClientError):
    """Raised when an invoice ID does not exist."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="INVOICE_NOT_FOUND",
            status_code=404,
            title="Invoice Not Found",
            correlation_id=correlation_id,
        )


class MerchantAccessDeniedError(PayLiteClientError):
    """Raised when a merchant attempts to access a resource owned by another merchant."""

    def __init__(
        self,
        detail: str = "Access denied: resource belongs to a different merchant.",
        *,
        correlation_id: str | None = None,
    ) -> None:
        super().__init__(
            detail,
            code="MERCHANT_ACCESS_DENIED",
            status_code=403,
            title="Merchant Access Denied",
            correlation_id=correlation_id,
        )


class InvalidPaymentStateError(PayLiteClientError):
    """Raised when an operation is invalid for the payment's current status."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="INVALID_PAYMENT_STATE",
            status_code=409,
            title="Invalid Payment State",
            correlation_id=correlation_id,
        )


class InsufficientRefundableAmountError(PayLiteClientError):
    """Raised when a refund exceeds the remaining refundable captured amount."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="INSUFFICIENT_REFUNDABLE_AMOUNT",
            status_code=409,
            title="Insufficient Refundable Amount",
            correlation_id=correlation_id,
        )


class InsufficientBalanceError(PayLiteClientError):
    """Raised when the merchant's available balance is insufficient for the refund."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="INSUFFICIENT_BALANCE",
            status_code=422,
            title="Insufficient Balance",
            correlation_id=correlation_id,
        )


class IdempotencyConflictError(PayLiteClientError):
    """Raised when an idempotency key is reused with different parameters."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="IDEMPOTENCY_CONFLICT",
            status_code=409,
            title="Idempotency Conflict",
            correlation_id=correlation_id,
        )


class InvalidClientRequestError(PayLiteClientError):
    """Raised when client arguments (UUIDs, pagination, amounts) are invalid."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="INVALID_REQUEST",
            status_code=400,
            title="Invalid Request",
            correlation_id=correlation_id,
        )


class MockDataError(PayLiteClientError):
    """Raised when mock JSON data files are missing or malformed."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="MOCK_DATA_ERROR",
            status_code=500,
            title="Mock Data Error",
            correlation_id=correlation_id,
        )


class BackendNotImplementedError(PayLiteClientError):
    """Raised when a REST adapter placeholder is invoked before Java API integration."""

    def __init__(self, detail: str, *, correlation_id: str | None = None) -> None:
        super().__init__(
            detail,
            code="BACKEND_NOT_IMPLEMENTED",
            status_code=501,
            title="Backend Not Implemented",
            correlation_id=correlation_id,
        )


class DownstreamServiceUnavailableError(PayLiteClientError):
    """Raised when a downstream PayLite service is unreachable or returns 5xx."""

    def __init__(
        self,
        detail: str = "Downstream PayLite service is currently unavailable.",
        *,
        correlation_id: str | None = None,
    ) -> None:
        super().__init__(
            detail,
            code="DOWNSTREAM_UNAVAILABLE",
            status_code=503,
            title="Service Unavailable",
            correlation_id=correlation_id,
        )


class DownstreamTimeoutError(PayLiteClientError):
    """Raised when a downstream PayLite service request times out."""

    def __init__(
        self,
        detail: str = "Downstream PayLite service request timed out.",
        *,
        correlation_id: str | None = None,
    ) -> None:
        super().__init__(
            detail,
            code="DOWNSTREAM_TIMEOUT",
            status_code=504,
            title="Gateway Timeout",
            correlation_id=correlation_id,
        )


class DownstreamBadResponseError(PayLiteClientError):
    """Raised when a downstream PayLite service returns an unexpected or malformed payload."""

    def __init__(
        self,
        detail: str = "Downstream PayLite service returned an invalid response.",
        *,
        correlation_id: str | None = None,
    ) -> None:
        super().__init__(
            detail,
            code="DOWNSTREAM_INVALID_RESPONSE",
            status_code=502,
            title="Bad Gateway",
            correlation_id=correlation_id,
        )


class RefundHistoryUnavailableError(PayLiteClientError):
    """Raised when refund transaction history cannot be retrieved for a payment."""

    def __init__(
        self,
        detail: str = (
            "Refund transaction history could not be retrieved for this payment, "
            "so the remaining refundable amount cannot be verified."
        ),
        *,
        correlation_id: str | None = None,
    ) -> None:
        super().__init__(
            detail,
            code="REFUND_HISTORY_UNAVAILABLE",
            status_code=502,
            title="Refund History Unavailable",
            correlation_id=correlation_id,
        )
