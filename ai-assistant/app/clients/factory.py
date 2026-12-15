"""Centralized factory functions selecting mock or REST PayLite backend adapters."""

from app.clients.invoice_client import InvoiceClient, MockInvoiceClient, RestInvoiceClient
from app.clients.ledger_client import LedgerClient, MockLedgerClient, RestLedgerClient
from app.clients.payment_client import MockPaymentClient, PaymentClient, RestPaymentClient
from app.config.settings import Settings, get_settings


def get_payment_client(settings: Settings | None = None) -> PaymentClient:
    """Instantiate the configured PaymentClient adapter (`mock` or `rest`)."""
    cfg = settings or get_settings()
    if cfg.payment_backend == "rest":
        return RestPaymentClient(
            base_url=cfg.payments_api_url,
            timeout=cfg.backend_api_timeout,
        )
    return MockPaymentClient(data_file=cfg.resolved_mock_data_dir / "mock_payments.json")


def get_ledger_client(settings: Settings | None = None) -> LedgerClient:
    """Instantiate the configured LedgerClient adapter (`mock` or `rest`)."""
    cfg = settings or get_settings()
    if cfg.ledger_backend == "rest":
        return RestLedgerClient(
            base_url=cfg.ledger_api_url,
            timeout=cfg.backend_api_timeout,
        )
    return MockLedgerClient(data_file=cfg.resolved_mock_data_dir / "mock_ledger.json")


def get_invoice_client(settings: Settings | None = None) -> InvoiceClient:
    """Instantiate the configured InvoiceClient adapter (`mock` or `rest`)."""
    cfg = settings or get_settings()
    if cfg.invoice_backend == "rest":
        return RestInvoiceClient(
            base_url=cfg.invoices_api_url,
            timeout=cfg.backend_api_timeout,
        )
    return MockInvoiceClient(data_file=cfg.resolved_mock_data_dir / "mock_invoices.json")
