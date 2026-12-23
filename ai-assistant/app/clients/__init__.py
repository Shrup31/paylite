"""PayLite backend client interfaces, adapters, factories, and exceptions."""

from app.clients.base import MerchantContext, MerchantIdentity
from app.clients.exceptions import (
    BackendNotImplementedError,
    IdempotencyConflictError,
    InsufficientBalanceError,
    InsufficientRefundableAmountError,
    InvalidClientRequestError,
    InvalidPaymentStateError,
    InvoiceNotFoundError,
    LedgerAccountNotFoundError,
    MerchantAccessDeniedError,
    MockDataError,
    PayLiteClientError,
    PaymentNotFoundError,
    RefundHistoryUnavailableError,
)
from app.clients.factory import get_invoice_client, get_ledger_client, get_payment_client
from app.clients.invoice_client import InvoiceClient, MockInvoiceClient, RestInvoiceClient
from app.clients.ledger_client import LedgerClient, MockLedgerClient, RestLedgerClient
from app.clients.payment_client import MockPaymentClient, PaymentClient, RestPaymentClient

__all__ = [
    "BackendNotImplementedError",
    "IdempotencyConflictError",
    "InsufficientBalanceError",
    "InsufficientRefundableAmountError",
    "InvalidClientRequestError",
    "InvalidPaymentStateError",
    "InvoiceClient",
    "InvoiceNotFoundError",
    "LedgerAccountNotFoundError",
    "LedgerClient",
    "MerchantAccessDeniedError",
    "MerchantContext",
    "MerchantIdentity",
    "MockDataError",
    "MockInvoiceClient",
    "MockLedgerClient",
    "MockPaymentClient",
    "PayLiteClientError",
    "PaymentClient",
    "PaymentNotFoundError",
    "RefundHistoryUnavailableError",
    "RestInvoiceClient",
    "RestLedgerClient",
    "RestPaymentClient",
    "get_invoice_client",
    "get_ledger_client",
    "get_payment_client",
]
