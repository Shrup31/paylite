"""Unit tests for read-only MockLedgerClient and RestLedgerClient."""

from decimal import Decimal
from pathlib import Path
import shutil
from uuid import UUID

import httpx
import pytest

from app.clients.base import MerchantContext
from app.clients.exceptions import (
    DownstreamBadResponseError,
    DownstreamServiceUnavailableError,
    DownstreamTimeoutError,
    InvalidClientRequestError,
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


def test_rest_ledger_client_discovers_multi_currency_accounts_and_balance() -> None:
    inr_acc = UUID("d1000000-0000-4000-8000-000000000011")
    usd_acc = UUID("d1000000-0000-4000-8000-000000000012")
    assert inr_acc != MERCHANT_1
    ctx = MerchantContext(
        userId=UUID("99999999-9999-4999-8999-999999999901"),
        merchantId=MERCHANT_1,
        role="MERCHANT_ADMIN",
        permissions=["LEDGER_READ"],
        access_token="jwt-token-m3",
    )
    calls: list[tuple[str, dict[str, str]]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append((request.url.path, dict(request.headers)))
        if request.url.path == "/api/v1/ledger/accounts":
            return httpx.Response(
                200,
                json={
                    "content": [
                        {
                            "id": str(inr_acc),
                            "merchantId": str(MERCHANT_1),
                            "accountName": f"Merchant {MERCHANT_1} payable",
                            "accountType": "MERCHANT_PAYABLE",
                            "normalBalance": "CREDIT",
                            "currency": "INR",
                            "status": "ACTIVE",
                            "createdAt": "2026-12-01T00:00:00Z",
                        },
                        {
                            "id": str(usd_acc),
                            "merchantId": str(MERCHANT_1),
                            "accountName": f"Merchant {MERCHANT_1} payable USD",
                            "accountType": "MERCHANT_PAYABLE",
                            "normalBalance": "CREDIT",
                            "currency": "USD",
                            "status": "ACTIVE",
                            "createdAt": "2026-12-01T00:00:00Z",
                        },
                    ],
                    "page": 0,
                    "size": 100,
                    "totalElements": 2,
                    "totalPages": 1,
                },
            )
        if request.url.path == f"/api/v1/ledger/accounts/{inr_acc}/balance":
            return httpx.Response(
                200,
                json={
                    "accountId": str(inr_acc),
                    "currency": "INR",
                    "normalBalance": "CREDIT",
                    "balance": 2128.00,
                    "asOf": "2026-12-15T09:00:00Z",
                },
            )
        if request.url.path == f"/api/v1/ledger/accounts/{usd_acc}/balance":
            return httpx.Response(
                200,
                json={
                    "accountId": str(usd_acc),
                    "currency": "USD",
                    "normalBalance": "CREDIT",
                    "balance": 117.60,
                    "asOf": "2026-12-15T09:00:00Z",
                },
            )
        if request.url.path == f"/api/v1/ledger/accounts/{inr_acc}/statement":
            return httpx.Response(
                200,
                json={
                    "content": [
                        {
                            "entryId": "e1000000-0000-4000-8000-000000000001",
                            "transactionId": "f1000000-0000-4000-8000-000000000001",
                            "transactionType": "CAPTURE",
                            "referenceId": "a1000000-0000-4000-8000-000000000001",
                            "entryType": "CREDIT",
                            "amount": 1477.50,
                            "currency": "INR",
                            "createdAt": "2026-12-09T09:01:15Z",
                        }
                    ],
                    "page": 0,
                    "size": 100,
                    "totalElements": 1,
                    "totalPages": 1,
                },
            )
        return httpx.Response(404, json={"code": "ACCOUNT_NOT_FOUND", "detail": "Account not found."})

    with httpx.Client(transport=httpx.MockTransport(handler)) as mock_http:
        rest = RestLedgerClient("http://localhost:8083", timeout=5.0, http_client=mock_http)

        bal_inr = rest.get_balance(ctx, "INR", correlation_id="corr-l-1")
        assert bal_inr.account_id == inr_acc
        assert str(bal_inr.available_balance) == "2128.00"
        assert calls[0][0] == "/api/v1/ledger/accounts"
        assert calls[1][0] == f"/api/v1/ledger/accounts/{inr_acc}/balance"
        assert calls[1][1]["authorization"] == "Bearer jwt-token-m3"
        assert calls[1][1]["x-correlation-id"] == "corr-l-1"

        bal_usd = rest.get_balance(ctx, "USD", correlation_id="corr-l-2")
        assert bal_usd.account_id == usd_acc
        assert str(bal_usd.available_balance) == "117.60"

        txs = rest.list_recent_transactions(ctx, currency="INR", correlation_id="corr-l-3")
        assert txs.total_items == 1
        assert txs.items[0].transaction_type == LedgerTransactionType.CAPTURE

        with pytest.raises(InvalidClientRequestError):
            rest.get_balance(ctx, "EUR", correlation_id="corr-l-4")

    # Missing account for requested currency -> LedgerAccountNotFoundError
    def inr_only_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "content": [
                    {
                        "id": str(inr_acc),
                        "merchantId": str(MERCHANT_1),
                        "accountName": "Merchant payable INR",
                        "accountType": "MERCHANT_PAYABLE",
                        "normalBalance": "CREDIT",
                        "currency": "INR",
                        "status": "ACTIVE",
                        "createdAt": "2026-12-01T00:00:00Z",
                    }
                ],
                "page": 0,
                "size": 100,
                "totalElements": 1,
                "totalPages": 1,
            },
        )

    with httpx.Client(transport=httpx.MockTransport(inr_only_handler)) as inr_http:
        with pytest.raises(LedgerAccountNotFoundError):
            RestLedgerClient("http://localhost:8083", http_client=inr_http).get_balance(ctx, "USD")

    def timeout_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("slow", request=request)

    with httpx.Client(transport=httpx.MockTransport(timeout_handler)) as t_http:
        with pytest.raises(DownstreamTimeoutError):
            RestLedgerClient("http://localhost:8083", http_client=t_http).get_balance(ctx, "INR")

    def down_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("refused", request=request)

    with httpx.Client(transport=httpx.MockTransport(down_handler)) as d_http:
        with pytest.raises(DownstreamServiceUnavailableError):
            RestLedgerClient("http://localhost:8083", http_client=d_http).get_balance(ctx, "INR")

    def empty_accounts_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={"content": [], "page": 0, "size": 100, "totalElements": 0, "totalPages": 0},
        )

    with httpx.Client(transport=httpx.MockTransport(empty_accounts_handler)) as empty_http:
        with pytest.raises(LedgerAccountNotFoundError):
            RestLedgerClient("http://localhost:8083", http_client=empty_http).get_balance(ctx, "INR")

    def bad_json_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, content=b"{not-valid-json")

    with httpx.Client(transport=httpx.MockTransport(bad_json_handler)) as bad_http:
        with pytest.raises(DownstreamBadResponseError):
            RestLedgerClient("http://localhost:8083", http_client=bad_http).get_balance(ctx, "INR")
