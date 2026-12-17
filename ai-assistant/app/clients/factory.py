"""Centralized factory functions selecting mock or REST PayLite backend adapters."""

import logging

import httpx

from app.clients.invoice_client import InvoiceClient, MockInvoiceClient, RestInvoiceClient
from app.clients.ledger_client import LedgerClient, MockLedgerClient, RestLedgerClient
from app.clients.payment_client import MockPaymentClient, PaymentClient, RestPaymentClient
from app.config.settings import Settings, get_settings

logger = logging.getLogger(__name__)

_VALID_BACKENDS = frozenset({"mock", "rest"})


def _build_service_timeout(cfg: Settings) -> httpx.Timeout:
    connect = cfg.resolved_service_connect_timeout
    read = cfg.resolved_service_read_timeout
    return httpx.Timeout(connect=connect, read=read, write=read, pool=connect)


def _validate_backend_mode(name: str, mode: str) -> str:
    normalized = str(mode or "").strip().lower()
    if normalized not in _VALID_BACKENDS:
        raise ValueError(
            f"Invalid {name} value '{mode}'. Expected 'mock' or 'rest'."
        )
    return normalized


def get_payment_client(settings: Settings | None = None) -> PaymentClient:
    """Instantiate the configured PaymentClient adapter (`mock` or `rest`)."""
    cfg = settings or get_settings()
    backend = _validate_backend_mode("PAYMENT_BACKEND", cfg.payment_backend)
    if backend == "rest":
        base_url = cfg.resolved_payment_service_base_url
        client: PaymentClient = RestPaymentClient(
            base_url=base_url,
            timeout=_build_service_timeout(cfg),
        )
        logger.info(
            "Selected backend=%s client=%s service=payments target=%s",
            backend,
            type(client).__name__,
            base_url,
        )
        return client
    data_file = cfg.resolved_mock_data_dir / "mock_payments.json"
    client = MockPaymentClient(data_file=data_file)
    logger.info(
        "Selected backend=%s client=%s service=payments target=%s",
        backend,
        type(client).__name__,
        data_file,
    )
    return client


def get_ledger_client(settings: Settings | None = None) -> LedgerClient:
    """Instantiate the configured LedgerClient adapter (`mock` or `rest`)."""
    cfg = settings or get_settings()
    backend = _validate_backend_mode("LEDGER_BACKEND", cfg.ledger_backend)
    if backend == "rest":
        base_url = cfg.resolved_ledger_service_base_url
        client: LedgerClient = RestLedgerClient(
            base_url=base_url,
            timeout=_build_service_timeout(cfg),
        )
        logger.info(
            "Selected backend=%s client=%s service=ledger target=%s",
            backend,
            type(client).__name__,
            base_url,
        )
        return client
    data_file = cfg.resolved_mock_data_dir / "mock_ledger.json"
    client = MockLedgerClient(data_file=data_file)
    logger.info(
        "Selected backend=%s client=%s service=ledger target=%s",
        backend,
        type(client).__name__,
        data_file,
    )
    return client


def get_invoice_client(settings: Settings | None = None) -> InvoiceClient:
    """Instantiate the configured InvoiceClient adapter (`mock` or `rest`)."""
    cfg = settings or get_settings()
    backend = _validate_backend_mode("INVOICE_BACKEND", cfg.invoice_backend)
    if backend == "rest":
        base_url = cfg.resolved_invoice_service_base_url
        client: InvoiceClient = RestInvoiceClient(
            base_url=base_url,
            timeout=_build_service_timeout(cfg),
        )
        logger.info(
            "Selected backend=%s client=%s service=invoices target=%s",
            backend,
            type(client).__name__,
            base_url,
        )
        return client
    data_file = cfg.resolved_mock_data_dir / "mock_invoices.json"
    client = MockInvoiceClient(data_file=data_file)
    logger.info(
        "Selected backend=%s client=%s service=invoices target=%s",
        backend,
        type(client).__name__,
        data_file,
    )
    return client
