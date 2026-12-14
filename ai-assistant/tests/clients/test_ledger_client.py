"""Unit tests for read-only MockLedgerClient and RestLedgerClient."""

from decimal import Decimal
from pathlib import Path
import shutil
from uuid import UUID

import pytest

from app.clients.exceptions import (
    BackendNotImplementedError,
    LedgerAccountNotFoundError,
)
from app.clients.ledger_client import MockLedgerClient, RestLedgerClient
from app.schemas.ledger import LedgerTransactionType

ROOT_TOOLS = Path(__file__).resolve().parents[3] / "tools"
MERCHANT_1 = UUID("11111111-1111-4111-8111-111111111111")
MERCHANT_2 = UUID("22222222-2222-4222-8222-222222222222")
MERCHANT_3 = UUID("33333333-3333-4333-8333-333333333333")


@pytest.fixture()
def ledger_client(tmp_path: Path) -> MockLedgerClient:
    temp_file = tmp_path / "mock_ledger.json"
    shutil.copy2(ROOT_TOOLS / "mock_ledger.json", temp_file)
    return MockLedgerClient(data_file=temp_file)


def test_get_balance_supports_multiple_currencies(ledger_client: MockLedgerClient) -> None:
    inr = ledger_client.get_balance(MERCHANT_1, currency="INR")
    usd = ledger_client.get_balance(MERCHANT_1, currency="USD")

    assert inr.merchant_id == MERCHANT_1
    assert inr.currency == "INR"
    assert inr.available_balance == Decimal("2128.00")

    assert usd.merchant_id == MERCHANT_1
    assert usd.currency == "USD"
    assert usd.available_balance == Decimal("117.60")


def test_get_balance_nonexistent_account_and_merchant_isolation(ledger_client: MockLedgerClient) -> None:
    unknown_merchant = UUID("99999999-9999-4999-8999-999999999999")
    with pytest.raises(LedgerAccountNotFoundError) as exc_info:
        ledger_client.get_balance(unknown_merchant, currency="INR")
    assert exc_info.value.code == "LEDGER_ACCOUNT_NOT_FOUND"

    # Merchant 3 only has INR, not USD, and cannot access Merchant 1/2's USD balances.
    with pytest.raises(LedgerAccountNotFoundError):
        ledger_client.get_balance(MERCHANT_3, currency="USD")

    m2_inr = ledger_client.get_balance(MERCHANT_2, currency="INR")
    assert m2_inr.merchant_id == MERCHANT_2
    assert m2_inr.available_balance != ledger_client.get_balance(MERCHANT_1, "INR").available_balance


def test_list_recent_transactions_ordering_pagination_and_types(ledger_client: MockLedgerClient) -> None:
    page1 = ledger_client.list_recent_transactions(MERCHANT_1, limit=3, page=1)
    page2 = ledger_client.list_recent_transactions(MERCHANT_1, limit=3, page=2)

    assert page1.total_items == 7
    assert page1.total_pages == 3
    assert len(page1.items) == 3
    assert len(page2.items) == 3
    assert page1.items[0].created_at >= page1.items[1].created_at >= page1.items[2].created_at
    assert page1.items[2].created_at >= page2.items[0].created_at
    assert all(tx.merchant_id == MERCHANT_1 for tx in page1.items + page2.items)

    payouts = ledger_client.list_recent_transactions(
        MERCHANT_1,
        limit=10,
        page=1,
        transaction_type=LedgerTransactionType.PAYOUT,
    )
    assert payouts.total_items == 1
    assert payouts.items[0].transaction_type == LedgerTransactionType.PAYOUT


def test_ledger_client_is_strictly_read_only(ledger_client: MockLedgerClient) -> None:
    before = ledger_client.data_file.read_text(encoding="utf-8")
    _ = ledger_client.get_balance(MERCHANT_1, "INR")
    _ = ledger_client.list_recent_transactions(MERCHANT_1, limit=10, page=1)
    after = ledger_client.data_file.read_text(encoding="utf-8")

    assert before == after
    for forbidden in ("post_entry", "create_payout", "update_balance", "delete_entry"):
        assert not hasattr(ledger_client, forbidden)


def test_rest_ledger_client_placeholder_raises() -> None:
    rest = RestLedgerClient("http://localhost:8083")
    with pytest.raises(BackendNotImplementedError):
        rest.get_balance(MERCHANT_1, "INR")
