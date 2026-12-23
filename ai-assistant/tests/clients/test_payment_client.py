"""Unit tests for MockPaymentClient and RestPaymentClient."""

from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
import json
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
    IdempotencyConflictError,
    InsufficientRefundableAmountError,
    InvalidPaymentStateError,
    MerchantAccessDeniedError,
    MockDataError,
    PaymentNotFoundError,
    RefundHistoryUnavailableError,
)
from app.clients.payment_client import MockPaymentClient, RestPaymentClient
from app.schemas.payment import PaymentStatus
from app.schemas.refund import RefundStatus

ROOT_TOOLS = Path(__file__).resolve().parents[3] / "tools"
MERCHANT_1 = UUID("11111111-1111-4111-8111-111111111111")
MERCHANT_2 = UUID("22222222-2222-4222-8222-222222222222")

P1_CAPTURED_INR = UUID("a1000000-0000-4000-8000-000000000001")  # 1500.00 INR
P1_PARTIAL_INR = UUID("a1000000-0000-4000-8000-000000000002")   # 2500.00 INR (1000.00 refunded)
P1_FAILED_INR = UUID("a1000000-0000-4000-8000-000000000004")    # FAILED
P1_REFUNDED_INR = UUID("a1000000-0000-4000-8000-000000000005")  # REFUNDED
P1_AUTHORIZED_INR = UUID("a1000000-0000-4000-8000-000000000006")
P2_CAPTURED_USD = UUID("b2000000-0000-4000-8000-000000000001")


@pytest.fixture()
def payment_client(tmp_path: Path) -> MockPaymentClient:
    temp_file = tmp_path / "mock_payments.json"
    shutil.copy2(ROOT_TOOLS / "mock_payments.json", temp_file)
    return MockPaymentClient(data_file=temp_file)


def test_get_existing_payment_and_merchant_context(payment_client: MockPaymentClient) -> None:
    ctx = MerchantContext(
        userId=UUID("99999999-9999-4999-8999-999999999999"),
        merchantId=MERCHANT_1,
        role="MERCHANT_ADMIN",
        permissions=["PAYMENT_READ"],
    )
    record = payment_client.get_payment_status(P1_CAPTURED_INR, ctx, correlation_id="corr-pay-1")

    assert record.payment_id == P1_CAPTURED_INR
    assert record.merchant_id == MERCHANT_1
    assert record.amount == Decimal("1500.00")
    assert record.currency == "INR"
    assert record.status == PaymentStatus.CAPTURED
    assert record.card_last_four == "4242"


def test_get_nonexistent_payment_raises_not_found(payment_client: MockPaymentClient) -> None:
    missing_id = UUID("00000000-0000-4000-8000-000000000999")
    with pytest.raises(PaymentNotFoundError) as exc_info:
        payment_client.get_payment_status(missing_id, MERCHANT_1)
    assert exc_info.value.code == "PAYMENT_NOT_FOUND"


def test_merchant_isolation_blocks_other_merchant_payment(payment_client: MockPaymentClient) -> None:
    with pytest.raises(MerchantAccessDeniedError) as exc_info:
        payment_client.get_payment_status(P2_CAPTURED_USD, MERCHANT_1)
    assert exc_info.value.code == "MERCHANT_ACCESS_DENIED"


def test_list_recent_payments_pagination_and_status_filter(payment_client: MockPaymentClient) -> None:
    page1 = payment_client.list_recent_payments(MERCHANT_1, limit=2, page=1)
    page2 = payment_client.list_recent_payments(MERCHANT_1, limit=2, page=2)

    assert page1.total_items == 6
    assert page1.total_pages == 3
    assert len(page1.items) == 2
    assert len(page2.items) == 2
    assert page1.items[0].created_at >= page1.items[1].created_at >= page2.items[0].created_at
    assert all(p.merchant_id == MERCHANT_1 for p in page1.items + page2.items)

    failed_only = payment_client.list_recent_payments(
        MERCHANT_1,
        limit=10,
        page=1,
        status=PaymentStatus.FAILED,
    )
    assert failed_only.total_items == 1
    assert failed_only.items[0].decline_code == "INSUFFICIENT_FUNDS"


def test_create_full_refund_and_persistence(payment_client: MockPaymentClient) -> None:
    refund = payment_client.create_refund(
        P1_CAPTURED_INR,
        MERCHANT_1,
        Decimal("1500.00"),
        idempotency_key="refund-full-001",
        reason="Customer requested full refund",
    )

    assert refund.status == RefundStatus.PROCESSED
    assert refund.amount == Decimal("1500.00")
    assert refund.currency == "INR"

    # Reload via a fresh client reading the same JSON file to verify persistence.
    reloaded = MockPaymentClient(data_file=payment_client.data_file)
    updated_payment = reloaded.get_payment_status(P1_CAPTURED_INR, MERCHANT_1)
    assert updated_payment.status == PaymentStatus.REFUNDED


def test_create_multiple_partial_refunds_and_reject_excess(payment_client: MockPaymentClient) -> None:
    # P1_PARTIAL_INR has amount 2500.00 and 1000.00 already refunded -> 1500.00 remaining.
    r1 = payment_client.create_refund(
        P1_PARTIAL_INR,
        MERCHANT_1,
        Decimal("500.00"),
        idempotency_key="partial-01",
    )
    assert r1.amount == Decimal("500.00")
    assert payment_client.get_payment_status(P1_PARTIAL_INR, MERCHANT_1).status == PaymentStatus.PARTIALLY_REFUNDED

    with pytest.raises(InsufficientRefundableAmountError) as exc_info:
        payment_client.create_refund(
            P1_PARTIAL_INR,
            MERCHANT_1,
            Decimal("1000.01"),
            idempotency_key="partial-02-too-high",
        )
    assert exc_info.value.code == "INSUFFICIENT_REFUNDABLE_AMOUNT"

    # Refund exact remaining 1000.00 -> transitions to REFUNDED.
    r2 = payment_client.create_refund(
        P1_PARTIAL_INR,
        MERCHANT_1,
        Decimal("1000.00"),
        idempotency_key="partial-03-final",
    )
    assert r2.amount == Decimal("1000.00")
    assert payment_client.get_payment_status(P1_PARTIAL_INR, MERCHANT_1).status == PaymentStatus.REFUNDED


@pytest.mark.parametrize("invalid_payment_id", [P1_FAILED_INR, P1_AUTHORIZED_INR])
def test_reject_refund_on_invalid_payment_status(
    payment_client: MockPaymentClient,
    invalid_payment_id: UUID,
) -> None:
    with pytest.raises(InvalidPaymentStateError):
        payment_client.create_refund(
            invalid_payment_id,
            MERCHANT_1,
            Decimal("100.00"),
            idempotency_key=f"invalid-{invalid_payment_id}",
        )


def test_reject_refund_on_already_refunded_or_other_merchant(payment_client: MockPaymentClient) -> None:
    with pytest.raises(InsufficientRefundableAmountError):
        payment_client.create_refund(
            P1_REFUNDED_INR,
            MERCHANT_1,
            Decimal("10.00"),
            idempotency_key="already-refunded-key",
        )

    with pytest.raises(MerchantAccessDeniedError):
        payment_client.create_refund(
            P2_CAPTURED_USD,
            MERCHANT_1,
            Decimal("10.00"),
            idempotency_key="cross-merchant-refund",
        )


def test_idempotency_replay_and_conflict(payment_client: MockPaymentClient) -> None:
    first = payment_client.create_refund(
        P1_CAPTURED_INR,
        MERCHANT_1,
        Decimal("400.00"),
        idempotency_key="idem-key-123",
    )
    replay = payment_client.create_refund(
        P1_CAPTURED_INR,
        MERCHANT_1,
        Decimal("400.00"),
        idempotency_key="idem-key-123",
    )
    assert replay.refund_id == first.refund_id

    data = json.loads(payment_client.data_file.read_text(encoding="utf-8"))
    matching_refunds = [r for r in data["refunds"] if r["idempotency_key"] == "idem-key-123"]
    assert len(matching_refunds) == 1

    with pytest.raises(IdempotencyConflictError) as exc_info:
        payment_client.create_refund(
            P1_CAPTURED_INR,
            MERCHANT_1,
            Decimal("500.00"),
            idempotency_key="idem-key-123",
        )
    assert exc_info.value.code == "IDEMPOTENCY_CONFLICT"


def test_concurrent_refunds_cannot_exceed_captured_amount(payment_client: MockPaymentClient) -> None:
    # P1_CAPTURED_INR is 1500.00. Launch 6 concurrent 500.00 refund requests -> at most 3 can succeed!
    def attempt(idx: int) -> str:
        try:
            payment_client.create_refund(
                P1_CAPTURED_INR,
                MERCHANT_1,
                Decimal("500.00"),
                idempotency_key=f"concurrent-key-{idx}",
            )
            return "OK"
        except InsufficientRefundableAmountError:
            return "REJECTED"

    with ThreadPoolExecutor(max_workers=6) as pool:
        outcomes = list(pool.map(attempt, range(6)))

    assert outcomes.count("OK") == 3
    assert outcomes.count("REJECTED") == 3
    assert payment_client.get_payment_status(P1_CAPTURED_INR, MERCHANT_1).status == PaymentStatus.REFUNDED


def test_get_remaining_refundable_amount_and_rest_placeholder(payment_client: MockPaymentClient) -> None:
    assert payment_client.get_remaining_refundable_amount(P1_CAPTURED_INR, MERCHANT_1) == Decimal("1500.00")
    assert payment_client.get_remaining_refundable_amount(P1_PARTIAL_INR, MERCHANT_1) == Decimal("1500.00")
    assert payment_client.get_remaining_refundable_amount(P1_REFUNDED_INR, MERCHANT_1) == Decimal("0.00")

    with pytest.raises(InvalidPaymentStateError):
        payment_client.get_remaining_refundable_amount(P1_FAILED_INR, MERCHANT_1)


def test_rest_payment_client_module2_endpoints_headers_and_errors() -> None:
    seen: list[tuple[str, str, dict[str, str], str]] = []
    ctx = MerchantContext(
        userId=UUID("99999999-9999-4999-8999-999999999901"),
        merchantId=MERCHANT_1,
        role="MERCHANT_ADMIN",
        permissions=["PAYMENT_READ", "REFUND_CREATE"],
        access_token="jwt-token-m2",
    )
    refund_id = "e1000000-0000-4000-8000-000000000099"

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append((request.method, str(request.url), dict(request.headers), request.content.decode("utf-8")))
        if request.url.path == f"/api/payments/{P1_CAPTURED_INR}":
            return httpx.Response(
                200,
                json={
                    "paymentId": str(P1_CAPTURED_INR),
                    "merchantReference": "ORD-1001",
                    "amount": 1500.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "CAPTURED",
                    "fee": 22.50,
                    "createdAt": "2026-12-09T09:00:00Z",
                    "merchantId": str(MERCHANT_1),
                    "failureReason": None,
                    "cardLastFour": "4242",
                    "updatedAt": "2026-12-09T09:01:15Z",
                },
            )
        if request.url.path == "/api/payments":
            return httpx.Response(
                200,
                json={
                    "content": [
                        {
                            "paymentId": str(P1_CAPTURED_INR),
                            "merchantReference": "ORD-1001",
                            "amount": 1500.00,
                            "currency": "INR",
                            "method": "CARD",
                            "status": "CAPTURED",
                            "fee": 22.50,
                            "createdAt": "2026-12-09T09:00:00Z",
                            "merchantId": str(MERCHANT_1),
                            "failureReason": None,
                            "cardLastFour": "4242",
                            "updatedAt": "2026-12-09T09:01:15Z",
                        }
                    ],
                    "page": 0,
                    "size": 5,
                    "totalElements": 1,
                    "totalPages": 1,
                    "first": True,
                    "last": True,
                },
            )
        if request.url.path == f"/api/payments/{P1_CAPTURED_INR}/refund":
            if request.headers.get("idempotency-key") == "conflict-key":
                return httpx.Response(
                    409,
                    json={"code": "IDEMPOTENCY_CONFLICT", "detail": "Idempotency key reused"},
                )
            return httpx.Response(
                200,
                json={
                    "refundId": refund_id,
                    "paymentId": str(P1_CAPTURED_INR),
                    "amount": 400.00,
                    "currency": "INR",
                    "fee": 0.00,
                    "netAmount": 400.00,
                    "totalRefundedAmount": 400.00,
                    "remainingRefundableAmount": 1100.00,
                    "paymentStatus": "PARTIALLY_REFUNDED",
                    "createdAt": "2026-12-15T09:00:00Z",
                },
            )
        return httpx.Response(404, json={"code": "PAYMENT_NOT_FOUND", "detail": "Payment not found."})

    with httpx.Client(transport=httpx.MockTransport(handler)) as mock_http:
        rest = RestPaymentClient("http://localhost:8082", timeout=5.0, http_client=mock_http)

        pay = rest.get_payment_status(P1_CAPTURED_INR, ctx, correlation_id="corr-p-1")
        assert pay.payment_id == P1_CAPTURED_INR
        assert pay.payment_method == "CARD"
        assert pay.platform_fee == Decimal("22.50")

        page = rest.list_recent_payments(ctx, limit=5, page=1, status="CAPTURED", correlation_id="corr-p-2")
        assert page.page == 1
        assert page.total_items == 1
        assert "page=0" in seen[1][1]
        assert "size=5" in seen[1][1]
        assert "status=CAPTURED" in seen[1][1]

        assert rest.get_remaining_refundable_amount(P1_CAPTURED_INR, ctx, correlation_id="corr-p-3") == Decimal("1500.00")

        ref = rest.create_refund(P1_CAPTURED_INR, ctx, Decimal("400.00"), "idem-rest-1", correlation_id="corr-p-4")
        assert str(ref.refund_id) == refund_id
        assert ref.amount == Decimal("400.00")
        assert seen[3][2]["authorization"] == "Bearer jwt-token-m2"
        assert seen[3][2]["x-correlation-id"] == "corr-p-4"
        assert seen[3][2]["idempotency-key"] == "idem-rest-1"
        assert json.loads(seen[3][3]) == {"amount": 400.0}

        with pytest.raises(IdempotencyConflictError):
            rest.create_refund(P1_CAPTURED_INR, ctx, Decimal("400.00"), "conflict-key", correlation_id="corr-p-5")

        missing_id = UUID("00000000-0000-4000-8000-000000000404")
        with pytest.raises(PaymentNotFoundError):
            rest.get_payment_status(missing_id, ctx, correlation_id="corr-p-404")

    def forbidden_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(403, json={"code": "ACCESS_DENIED", "detail": "Forbidden"})

    with httpx.Client(transport=httpx.MockTransport(forbidden_handler)) as f_http:
        with pytest.raises(MerchantAccessDeniedError):
            RestPaymentClient("http://localhost:8082", http_client=f_http).get_payment_status(P1_CAPTURED_INR, ctx)

    # Timeout, 503, and invalid JSON handling
    def timeout_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("slow", request=request)

    with httpx.Client(transport=httpx.MockTransport(timeout_handler)) as t_http:
        with pytest.raises(DownstreamTimeoutError):
            RestPaymentClient("http://localhost:8082", http_client=t_http).get_payment_status(P1_CAPTURED_INR, ctx)

    def bad_json_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, content=b"not-json")

    with httpx.Client(transport=httpx.MockTransport(bad_json_handler)) as b_http:
        with pytest.raises(DownstreamBadResponseError):
            RestPaymentClient("http://localhost:8082", http_client=b_http).get_payment_status(P1_CAPTURED_INR, ctx)

    def down_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(503, json={"detail": "down"})

    with httpx.Client(transport=httpx.MockTransport(down_handler)) as d_http:
        with pytest.raises(DownstreamServiceUnavailableError):
            RestPaymentClient("http://localhost:8082", http_client=d_http).get_payment_status(P1_CAPTURED_INR, ctx)


def test_rest_payment_client_uses_remaining_refundable_amount_when_provided() -> None:
    ctx = MerchantContext(
        userId=UUID("99999999-9999-4999-8999-999999999901"),
        merchantId=MERCHANT_1,
        role="MERCHANT_ADMIN",
        permissions=["PAYMENT_READ", "REFUND_CREATE"],
        access_token="jwt-token-m2",
    )

    def partial_handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == f"/api/payments/{P1_PARTIAL_INR}":
            return httpx.Response(
                200,
                json={
                    "paymentId": str(P1_PARTIAL_INR),
                    "merchantReference": "ORD-1002",
                    "amount": 5000.00,
                    "currency": "INR",
                    "method": "UPI",
                    "status": "PARTIALLY_REFUNDED",
                    "fee": 50.00,
                    "createdAt": "2026-12-09T11:30:00Z",
                    "merchantId": str(MERCHANT_1),
                    "updatedAt": "2026-12-10T08:15:00Z",
                },
            )
        if request.url.path == f"/api/payments/{P1_PARTIAL_INR}/refunds":
            return httpx.Response(
                200,
                json=[
                    {
                        "refundId": "f1000000-0000-4000-8000-000000000101",
                        "paymentId": str(P1_PARTIAL_INR),
                        "amount": 3000.00,
                        "currency": "INR",
                        "fee": 0.00,
                        "netAmount": 3000.00,
                        "createdAt": "2026-12-10T08:15:00Z",
                    }
                ],
            )
        return httpx.Response(404, json={"code": "PAYMENT_NOT_FOUND", "detail": "Not found"})

    with httpx.Client(transport=httpx.MockTransport(partial_handler)) as p_http:
        rest = RestPaymentClient("http://localhost:8082", http_client=p_http)
        assert rest.get_remaining_refundable_amount(P1_PARTIAL_INR, ctx) == Decimal("2000.00")


def test_list_payment_refunds_and_fail_closed_unavailable_history(tmp_path: Path) -> None:
    target = tmp_path / "mock_payments.json"
    pid = "7409a2f6-517c-4bd8-9498-840d78019983"
    target.write_text(
        json.dumps(
            {
                "payments": [
                    {
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-10K",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:10:00Z",
                    }
                ],
                "refunds": [
                    {
                        "refund_id": "f1000000-0000-4000-8000-000000000001",
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1),
                        "amount": "2000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "k1",
                        "reason": "Partial 1",
                        "created_at": "2026-12-10T10:05:00Z",
                    },
                    {
                        "refund_id": "f1000000-0000-4000-8000-000000000002",
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1),
                        "amount": "2000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "k2",
                        "reason": "Partial 2",
                        "created_at": "2026-12-10T10:10:00Z",
                    },
                ],
            }
        ),
        encoding="utf-8",
    )
    mock_client = MockPaymentClient(target)
    refunds = mock_client.list_payment_refunds(pid, MERCHANT_1)
    assert len(refunds) == 2
    summary = mock_client.get_refund_summary(pid, MERCHANT_1)
    assert summary.already_refunded_amount == Decimal("4000.00")
    assert summary.remaining_refundable_amount == Decimal("6000.00")

    # Missing 'refunds' dataset raises MockDataError instead of returning ₹0 refunded.
    target.write_text(
        json.dumps(
            {
                "payments": [
                    {
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-10K",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:10:00Z",
                    }
                ]
            }
        ),
        encoding="utf-8",
    )
    with pytest.raises(MockDataError):
        mock_client.list_payment_refunds(pid, MERCHANT_1)
    with pytest.raises(MockDataError):
        mock_client.get_refund_summary(pid, MERCHANT_1)

    # REST GET /api/payments/{paymentId}/refunds returning List<RefundHistoryResponse>
    # computes exact summary without double-subtracting, handles empty, paginated, and error responses.
    ctx = MerchantContext(
        userId=UUID("99999999-9999-4999-8999-999999999901"),
        merchantId=MERCHANT_1,
        role="MERCHANT_ADMIN",
        permissions=["PAYMENT_READ", "REFUND_CREATE"],
        access_token="jwt-token-m2",
    )
    recorded_urls: list[str] = []

    def with_refunds_handler(request: httpx.Request) -> httpx.Response:
        recorded_urls.append(f"{request.method} {request.url.path}")
        assert request.headers.get("authorization") == "Bearer jwt-token-m2"
        if request.url.path == f"/api/payments/{pid}":
            return httpx.Response(
                200,
                json={
                    "paymentId": pid,
                    "merchantReference": "ORD-10K",
                    "amount": 10000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "PARTIALLY_REFUNDED",
                    "fee": 150.00,
                    "createdAt": "2026-12-10T10:00:00Z",
                    "merchantId": str(MERCHANT_1),
                    "updatedAt": "2026-12-10T10:10:00Z",
                },
            )
        if request.url.path == f"/api/payments/{pid}/refunds":
            return httpx.Response(
                200,
                json=[
                    {
                        "refundId": "f1000000-0000-4000-8000-000000000001",
                        "paymentId": pid,
                        "amount": 2000.00,
                        "currency": "INR",
                        "fee": 0.00,
                        "netAmount": 2000.00,
                        "createdAt": "2026-12-10T10:05:00Z",
                    },
                    {
                        "refundId": "f1000000-0000-4000-8000-000000000002",
                        "paymentId": pid,
                        "amount": 2000.00,
                        "currency": "INR",
                        "fee": 0.00,
                        "netAmount": 2000.00,
                        "createdAt": "2026-12-10T10:10:00Z",
                    },
                ],
            )
        return httpx.Response(404, json={"code": "PAYMENT_NOT_FOUND", "detail": "Not found"})

    with httpx.Client(transport=httpx.MockTransport(with_refunds_handler)) as http:
        rest = RestPaymentClient("http://localhost:8082", http_client=http)
        rest_refunds = rest.list_payment_refunds(pid, ctx)
        assert len(rest_refunds) == 2
        assert f"GET /api/payments/{pid}/refunds" in recorded_urls
        rest_summary = rest.get_refund_summary(pid, ctx)
        assert rest_summary.already_refunded_amount == Decimal("4000.00")
        assert rest_summary.remaining_refundable_amount == Decimal("6000.00")

    # Paginated refund-history responses fetch all pages.
    def paginated_refunds_handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == f"/api/payments/{pid}/refunds"
        page = request.url.params.get("page", "0")
        if page == "0":
            return httpx.Response(
                200,
                json={
                    "content": [
                        {
                            "refundId": "f1000000-0000-4000-8000-000000000001",
                            "paymentId": pid,
                            "amount": 2000.00,
                            "currency": "INR",
                            "fee": 0.00,
                            "netAmount": 2000.00,
                            "createdAt": "2026-12-10T10:05:00Z",
                        }
                    ],
                    "page": 0,
                    "size": 1,
                    "totalPages": 2,
                    "last": False,
                },
            )
        return httpx.Response(
            200,
            json={
                "content": [
                    {
                        "refundId": "f1000000-0000-4000-8000-000000000002",
                        "paymentId": pid,
                        "amount": 2000.00,
                        "currency": "INR",
                        "fee": 0.00,
                        "netAmount": 2000.00,
                        "createdAt": "2026-12-10T10:10:00Z",
                    }
                ],
                "page": 1,
                "size": 1,
                "totalPages": 2,
                "last": True,
            },
        )

    with httpx.Client(transport=httpx.MockTransport(paginated_refunds_handler)) as http:
        rest = RestPaymentClient("http://localhost:8082", http_client=http)
        assert len(rest.list_payment_refunds(pid, ctx)) == 2

    # Empty array [] from GET /api/payments/{id}/refunds returns [],
    # and PARTIALLY_REFUNDED with [] fails closed with RefundHistoryUnavailableError.
    def empty_refunds_handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == f"/api/payments/{pid}":
            return httpx.Response(
                200,
                json={
                    "paymentId": pid,
                    "merchantReference": "ORD-10K",
                    "amount": 10000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "PARTIALLY_REFUNDED",
                    "fee": 150.00,
                    "createdAt": "2026-12-10T10:00:00Z",
                    "merchantId": str(MERCHANT_1),
                    "updatedAt": "2026-12-10T10:10:00Z",
                },
            )
        if request.url.path == f"/api/payments/{pid}/refunds":
            return httpx.Response(200, json=[])
        return httpx.Response(404, json={"code": "PAYMENT_NOT_FOUND", "detail": "Not found"})

    with httpx.Client(transport=httpx.MockTransport(empty_refunds_handler)) as http:
        rest = RestPaymentClient("http://localhost:8082", http_client=http)
        assert rest.list_payment_refunds(pid, ctx) == []
        with pytest.raises(RefundHistoryUnavailableError):
            rest.get_refund_summary(pid, ctx)

    # HTTP errors, timeouts, and invalid response structures on /refunds are normalized.
    with httpx.Client(
        transport=httpx.MockTransport(
            lambda r: httpx.Response(503, json={"detail": "down"})
        )
    ) as http:
        with pytest.raises(DownstreamServiceUnavailableError):
            RestPaymentClient("http://localhost:8082", http_client=http).list_payment_refunds(pid, ctx)

    def timeout_refunds_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("timed out", request=request)

    with httpx.Client(transport=httpx.MockTransport(timeout_refunds_handler)) as http:
        with pytest.raises(DownstreamTimeoutError):
            RestPaymentClient("http://localhost:8082", http_client=http).list_payment_refunds(pid, ctx)

    with httpx.Client(
        transport=httpx.MockTransport(lambda r: httpx.Response(200, json={"unexpected": "object"}))
    ) as http:
        with pytest.raises(DownstreamBadResponseError):
            RestPaymentClient("http://localhost:8082", http_client=http).list_payment_refunds(pid, ctx)

    with httpx.Client(
        transport=httpx.MockTransport(lambda r: httpx.Response(200, json=[{"bad": "item"}]))
    ) as http:
        with pytest.raises(DownstreamBadResponseError):
            RestPaymentClient("http://localhost:8082", http_client=http).list_payment_refunds(pid, ctx)
