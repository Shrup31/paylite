"""Unit tests for read-only MockInvoiceClient and RestInvoiceClient."""

from decimal import Decimal
from pathlib import Path
import shutil
from uuid import UUID

import pytest

from app.clients.exceptions import (
    BackendNotImplementedError,
    InvoiceNotFoundError,
    MerchantAccessDeniedError,
)
from app.clients.invoice_client import MockInvoiceClient, RestInvoiceClient
from app.schemas.invoice import InvoiceStatus

ROOT_TOOLS = Path(__file__).resolve().parents[3] / "tools"
MERCHANT_1 = UUID("11111111-1111-4111-8111-111111111111")
MERCHANT_2 = UUID("22222222-2222-4222-8222-222222222222")

INV_M1_PAID = UUID("1a000000-0000-4000-8000-000000000001")
INV_M2_PAID = UUID("2b000000-0000-4000-8000-000000000001")


@pytest.fixture()
def invoice_client(tmp_path: Path) -> MockInvoiceClient:
    temp_file = tmp_path / "mock_invoices.json"
    shutil.copy2(ROOT_TOOLS / "mock_invoices.json", temp_file)
    return MockInvoiceClient(data_file=temp_file)


def test_get_existing_invoice(invoice_client: MockInvoiceClient) -> None:
    inv = invoice_client.get_invoice(INV_M1_PAID, MERCHANT_1)

    assert inv.invoice_id == INV_M1_PAID
    assert inv.merchant_id == MERCHANT_1
    assert inv.invoice_number == "INV-2026-001"
    assert inv.subtotal + inv.tax_amount == inv.total_amount
    assert inv.total_amount == Decimal("1500.00")
    assert inv.status == InvoiceStatus.PAID
    assert inv.payment_id is not None


def test_get_nonexistent_invoice_and_merchant_isolation(invoice_client: MockInvoiceClient) -> None:
    missing = UUID("00000000-0000-4000-8000-000000000777")
    with pytest.raises(InvoiceNotFoundError) as exc_info:
        invoice_client.get_invoice(missing, MERCHANT_1)
    assert exc_info.value.code == "INVOICE_NOT_FOUND"

    with pytest.raises(MerchantAccessDeniedError) as denied:
        invoice_client.get_invoice(INV_M2_PAID, MERCHANT_1)
    assert denied.value.code == "MERCHANT_ACCESS_DENIED"


def test_list_invoices_pagination_filtering_and_ordering(invoice_client: MockInvoiceClient) -> None:
    page1 = invoice_client.list_invoices(MERCHANT_1, limit=2, page=1)
    page2 = invoice_client.list_invoices(MERCHANT_1, limit=2, page=2)

    assert page1.total_items == 4
    assert page1.total_pages == 2
    assert len(page1.items) == 2
    assert len(page2.items) == 2
    assert page1.items[0].created_at >= page1.items[1].created_at >= page2.items[0].created_at
    assert all(inv.merchant_id == MERCHANT_1 for inv in page1.items + page2.items)

    paid_only = invoice_client.list_invoices(MERCHANT_1, limit=10, page=1, status=InvoiceStatus.PAID)
    assert paid_only.total_items == 2
    assert all(inv.status == InvoiceStatus.PAID for inv in paid_only.items)


def test_rest_invoice_client_placeholder_raises() -> None:
    rest = RestInvoiceClient("http://localhost:8084")
    with pytest.raises(BackendNotImplementedError):
        rest.list_invoices(MERCHANT_1)
