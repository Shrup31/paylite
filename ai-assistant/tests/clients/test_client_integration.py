"""Cross-module integration tests for mock datasets, factory selection, and path resolution."""

import json
from pathlib import Path
from uuid import UUID

import pytest

from app.clients.factory import get_invoice_client, get_ledger_client, get_payment_client
from app.clients.invoice_client import MockInvoiceClient, RestInvoiceClient
from app.clients.ledger_client import MockLedgerClient, RestLedgerClient
from app.clients.payment_client import MockPaymentClient, RestPaymentClient
from app.config.settings import Settings
from app.schemas.invoice import InvoiceStatus
from app.schemas.ledger import LedgerTransactionType
from app.schemas.payment import PaymentStatus

ROOT_TOOLS = Path(__file__).resolve().parents[3] / "tools"


def test_cross_dataset_consistency() -> None:
    payments_data = json.loads((ROOT_TOOLS / "mock_payments.json").read_text(encoding="utf-8"))
    ledger_data = json.loads((ROOT_TOOLS / "mock_ledger.json").read_text(encoding="utf-8"))
    invoices_data = json.loads((ROOT_TOOLS / "mock_invoices.json").read_text(encoding="utf-8"))

    payment_merchants = {p["merchant_id"] for p in payments_data["payments"]}
    ledger_merchants = {a["merchant_id"] for a in ledger_data["accounts"]}
    invoice_merchants = {i["merchant_id"] for i in invoices_data["invoices"]}

    assert len(payment_merchants) >= 3
    assert payment_merchants == ledger_merchants == invoice_merchants

    payments_by_id = {p["payment_id"]: p for p in payments_data["payments"]}

    # Verify CAPTURE and REFUND ledger transactions reference valid payments for the same merchant.
    for tx in ledger_data["transactions"]:
        if tx["transaction_type"] in {
            LedgerTransactionType.CAPTURE.value,
            LedgerTransactionType.REFUND.value,
        }:
            ref_payment = payments_by_id.get(tx["reference_id"])
            assert ref_payment is not None
            assert ref_payment["merchant_id"] == tx["merchant_id"]
            assert ref_payment["currency"] == tx["currency"]

    # Verify PAID invoices link to valid captured/refunded payments for the same merchant.
    for inv in invoices_data["invoices"]:
        if inv["status"] == InvoiceStatus.PAID.value:
            linked_payment = payments_by_id.get(inv["payment_id"])
            assert linked_payment is not None
            assert linked_payment["merchant_id"] == inv["merchant_id"]
            assert linked_payment["status"] in {
                PaymentStatus.CAPTURED.value,
                PaymentStatus.PARTIALLY_REFUNDED.value,
                PaymentStatus.REFUNDED.value,
            }


def test_backend_factory_selection() -> None:
    mock_settings = Settings(
        payment_backend="mock",
        ledger_backend="mock",
        invoice_backend="mock",
        mock_data_dir=Path("../tools"),
    )
    assert isinstance(get_payment_client(mock_settings), MockPaymentClient)
    assert isinstance(get_ledger_client(mock_settings), MockLedgerClient)
    assert isinstance(get_invoice_client(mock_settings), MockInvoiceClient)

    rest_settings = Settings(
        payment_backend="rest",
        ledger_backend="rest",
        invoice_backend="rest",
    )
    assert isinstance(get_payment_client(rest_settings), RestPaymentClient)
    assert isinstance(get_ledger_client(rest_settings), RestLedgerClient)
    assert isinstance(get_invoice_client(rest_settings), RestInvoiceClient)


def test_clients_work_regardless_of_current_working_directory(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.chdir(tmp_path)
    settings = Settings()

    payment_client = get_payment_client(settings)
    ledger_client = get_ledger_client(settings)
    invoice_client = get_invoice_client(settings)

    merchant_1 = UUID("11111111-1111-4111-8111-111111111111")
    payments = payment_client.list_recent_payments(merchant_1, limit=5, page=1)
    balance = ledger_client.get_balance(merchant_1, currency="INR")
    invoices = invoice_client.list_invoices(merchant_1, limit=5, page=1)

    assert payments.total_items >= 1
    assert balance.currency == "INR"
    assert invoices.total_items >= 1
