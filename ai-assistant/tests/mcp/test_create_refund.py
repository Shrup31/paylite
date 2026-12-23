"""Tests for the two-step confirmed `create_refund` MCP tool."""

from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from decimal import Decimal
import json
import threading

from app.auth.auth_context import StaticAuthContextProvider
from app.clients.exceptions import MockDataError
from app.mcp.confirmation import InMemoryRefundConfirmationService
from app.mcp.dependencies import MCPDependencies
from app.mcp.tools.create_refund import execute_create_refund
from app.schemas.payment import PaymentStatus
from tests.mcp_helpers import MERCHANT_1_ID, MERCHANT_2_ID, make_auth_context

M1_CAPTURED_PAYMENT = "a1000000-0000-4000-8000-000000000001"  # 1500.00 INR
M1_PARTIAL_PAYMENT = "a1000000-0000-4000-8000-000000000002"   # 2500.00 INR (1000.00 refunded)
M1_FAILED_PAYMENT = "a1000000-0000-4000-8000-000000000004"
M2_CAPTURED_PAYMENT = "b2000000-0000-4000-8000-000000000001"


def test_create_refund_step1_requires_confirmation_and_does_not_execute(
    mcp_deps: MCPDependencies,
) -> None:
    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="500.00",
        reason="Partial return",
        deps=mcp_deps,
    )

    assert step1.success is True
    assert step1.status == "CONFIRMATION_REQUIRED"
    assert step1.amount == "500.00"
    assert step1.currency == "INR"
    assert step1.refund_type == "PARTIAL"
    assert step1.confirmation_token is not None

    # Payment status must remain CAPTURED until Step 2 confirms.
    payment = mcp_deps.payment_client.get_payment_status(M1_CAPTURED_PAYMENT, MERCHANT_1_ID)
    assert payment.status == PaymentStatus.CAPTURED


def test_create_refund_step2_executes_full_and_partial_refund(
    mcp_deps: MCPDependencies,
) -> None:
    # Full refund with omitted amount
    step1 = execute_create_refund(payment_id=M1_CAPTURED_PAYMENT, deps=mcp_deps)
    assert step1.status == "CONFIRMATION_REQUIRED"
    assert step1.refund_type == "FULL"
    assert step1.amount == "1500.00"

    step2 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert step2.success is True
    assert step2.status == "PROCESSED"
    assert step2.refund_id is not None
    assert step2.amount == "1500.00"
    assert (
        mcp_deps.payment_client.get_payment_status(M1_CAPTURED_PAYMENT, MERCHANT_1_ID).status
        == PaymentStatus.REFUNDED
    )

    # Reusing the same confirmation token must be rejected.
    reused = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert reused.success is False
    assert reused.error_code == "CONFIRMATION_TOKEN_ALREADY_USED"


def test_create_refund_rejects_invalid_and_expired_tokens(mcp_deps: MCPDependencies) -> None:
    invalid = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token="rfc_nonexistent_token",
        deps=mcp_deps,
    )
    assert invalid.success is False
    assert invalid.error_code == "INVALID_CONFIRMATION_TOKEN"

    now = [datetime(2026, 12, 14, 12, 0, 0, tzinfo=timezone.utc)]
    mcp_deps.confirmation_service = InMemoryRefundConfirmationService(
        ttl_seconds=60,
        clock=lambda: now[0],
    )
    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="200.00",
        deps=mcp_deps,
    )
    assert step1.confirmation_token is not None

    # Advance simulated clock past TTL.
    now[0] = now[0] + timedelta(seconds=61)
    expired = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert expired.success is False
    assert expired.error_code == "CONFIRMATION_TOKEN_EXPIRED"


def test_create_refund_enforces_merchant_isolation_and_parameter_binding(
    mcp_deps: MCPDependencies,
) -> None:
    # Merchant 1 cannot initiate refund on Merchant 2's payment.
    cross_init = execute_create_refund(
        payment_id=M2_CAPTURED_PAYMENT,
        amount="100.00",
        deps=mcp_deps,
    )
    assert cross_init.success is False
    assert cross_init.error_code == "MERCHANT_ACCESS_DENIED"

    # Merchant 1 issues a token for M1_CAPTURED_PAYMENT, then Merchant 2 tries to redeem it.
    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="300.00",
        deps=mcp_deps,
    )
    assert step1.confirmation_token is not None

    # Amount mismatch on Step 2 rejected
    wrong_amt = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="400.00",
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert wrong_amt.success is False
    assert wrong_amt.error_code == "CONFIRMATION_MISMATCH"

    # Payment mismatch on Step 2 rejected
    wrong_payment = execute_create_refund(
        payment_id=M1_PARTIAL_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert wrong_payment.success is False
    assert wrong_payment.error_code == "CONFIRMATION_MISMATCH"

    # Cross-merchant token redemption rejected
    mcp_deps.auth_provider = StaticAuthContextProvider(make_auth_context(MERCHANT_2_ID))
    stolen = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert stolen.success is False
    assert stolen.error_code == "MERCHANT_ACCESS_DENIED"


def test_create_refund_invalid_amounts_states_and_backend_failure(
    mcp_deps: MCPDependencies,
) -> None:
    neg = execute_create_refund(payment_id=M1_CAPTURED_PAYMENT, amount="-50.00", deps=mcp_deps)
    assert neg.success is False
    assert neg.error_code == "INVALID_INPUT"

    excess = execute_create_refund(
        payment_id=M1_PARTIAL_PAYMENT,
        amount="1600.00",  # only 1500.00 remaining
        deps=mcp_deps,
    )
    assert excess.success is False
    assert excess.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"

    failed_state = execute_create_refund(
        payment_id=M1_FAILED_PAYMENT,
        amount="100.00",
        deps=mcp_deps,
    )
    assert failed_state.success is False
    assert failed_state.error_code == "INVALID_PAYMENT_STATE"

    # Simulate transient backend failure during Step 2: token must NOT be marked consumed.
    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="100.00",
        deps=mcp_deps,
    )
    real_client = mcp_deps.payment_client

    class FailingCreateRefundClient:
        def create_refund(self, *args, **kwargs):
            raise MockDataError("Disk I/O failure")

    mcp_deps.payment_client = FailingCreateRefundClient()
    fail_step2 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert fail_step2.success is False
    assert fail_step2.error_code == "MOCK_DATA_ERROR"

    # Restoring the healthy client allows completing Step 2 cleanly with the unconsumed token.
    mcp_deps.payment_client = real_client
    ok_step2 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert ok_step2.success is True
    assert ok_step2.amount == Decimal("100.00") or ok_step2.amount == "100.00"


def test_reuse_of_confirmation_token_prevents_duplicate_refund(
    mcp_deps: MCPDependencies,
) -> None:
    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="350.00",
        deps=mcp_deps,
    )
    assert step1.status == "CONFIRMATION_REQUIRED"
    assert step1.confirmation_token is not None

    first_confirm = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert first_confirm.success is True
    assert first_confirm.status == "PROCESSED"

    second_confirm = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert second_confirm.success is False
    assert second_confirm.error_code == "CONFIRMATION_TOKEN_ALREADY_USED"

    data = json.loads(mcp_deps.payment_client.data_file.read_text(encoding="utf-8"))
    refunds_for_payment = [r for r in data["refunds"] if r["payment_id"] == M1_CAPTURED_PAYMENT]
    assert len(refunds_for_payment) == 1
    assert refunds_for_payment[0]["amount"] == "350.00"


def test_confirmation_token_bound_to_different_payment_leaves_target_unchanged(
    mcp_deps: MCPDependencies,
) -> None:
    before_b = mcp_deps.payment_client.get_payment_status(M1_PARTIAL_PAYMENT, MERCHANT_1_ID)
    before_remaining_b = mcp_deps.payment_client.get_remaining_refundable_amount(
        M1_PARTIAL_PAYMENT, MERCHANT_1_ID
    )

    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="200.00",
        deps=mcp_deps,
    )
    assert step1.confirmation_token is not None

    mismatch = execute_create_refund(
        payment_id=M1_PARTIAL_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert mismatch.success is False
    assert mismatch.error_code == "CONFIRMATION_MISMATCH"

    after_b = mcp_deps.payment_client.get_payment_status(M1_PARTIAL_PAYMENT, MERCHANT_1_ID)
    after_remaining_b = mcp_deps.payment_client.get_remaining_refundable_amount(
        M1_PARTIAL_PAYMENT, MERCHANT_1_ID
    )
    assert after_b.status == before_b.status
    assert after_remaining_b == before_remaining_b


def test_confirmation_token_used_by_another_merchant_leaves_all_data_unchanged(
    mcp_deps: MCPDependencies,
) -> None:
    before_raw = mcp_deps.payment_client.data_file.read_text(encoding="utf-8")

    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="250.00",
        deps=mcp_deps,
    )
    assert step1.confirmation_token is not None

    mcp_deps.auth_provider = StaticAuthContextProvider(make_auth_context(MERCHANT_2_ID))
    cross_merchant = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert cross_merchant.success is False
    assert cross_merchant.error_code == "MERCHANT_ACCESS_DENIED"

    after_raw = mcp_deps.payment_client.data_file.read_text(encoding="utf-8")
    assert after_raw == before_raw


def test_expired_confirmation_token_creates_no_refund(
    mcp_deps: MCPDependencies,
) -> None:
    before_raw = mcp_deps.payment_client.data_file.read_text(encoding="utf-8")
    now = [datetime(2026, 12, 14, 12, 0, 0, tzinfo=timezone.utc)]
    mcp_deps.confirmation_service = InMemoryRefundConfirmationService(
        ttl_seconds=30,
        clock=lambda: now[0],
    )

    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="300.00",
        deps=mcp_deps,
    )
    assert step1.confirmation_token is not None

    now[0] = now[0] + timedelta(seconds=31)
    expired = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert expired.success is False
    assert expired.error_code == "CONFIRMATION_TOKEN_EXPIRED"
    assert mcp_deps.payment_client.data_file.read_text(encoding="utf-8") == before_raw


def test_concurrent_refund_confirmation_requests(
    mcp_deps: MCPDependencies,
) -> None:
    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="1000.00",
        deps=mcp_deps,
    )
    assert step1.confirmation_token is not None
    token = step1.confirmation_token

    real_client = mcp_deps.payment_client
    in_flight_gate = threading.Event()
    entered_create_refund = threading.Event()
    create_refund_calls: list[str] = []
    calls_lock = threading.Lock()

    class SynchronizedPaymentClient:
        def __getattr__(self, name: str):
            return getattr(real_client, name)

        def create_refund(self, *args, **kwargs):
            with calls_lock:
                create_refund_calls.append(kwargs.get("idempotency_key") or args[3])
            entered_create_refund.set()
            in_flight_gate.wait(timeout=2.0)
            return real_client.create_refund(*args, **kwargs)

    mcp_deps.payment_client = SynchronizedPaymentClient()

    def confirm_attempt():
        return execute_create_refund(
            payment_id=M1_CAPTURED_PAYMENT,
            confirmation_token=token,
            deps=mcp_deps,
        )

    with ThreadPoolExecutor(max_workers=2) as pool:
        fut1 = pool.submit(confirm_attempt)
        assert entered_create_refund.wait(timeout=2.0)
        # While fut1 is executing create_refund, fut2 attempts concurrent confirmation with the same token.
        fut2 = pool.submit(confirm_attempt)
        res2 = fut2.result(timeout=2.0)
        in_flight_gate.set()
        res1 = fut1.result(timeout=2.0)

    outcomes = [res1, res2]
    successes = [r for r in outcomes if r.success]
    failures = [r for r in outcomes if not r.success]

    assert len(successes) == 1
    assert successes[0].status == "PROCESSED"
    assert successes[0].amount == "1000.00"
    assert len(failures) == 1
    assert failures[0].error_code == "CONFIRMATION_TOKEN_ALREADY_USED"
    assert len(create_refund_calls) == 1

    data = json.loads(real_client.data_file.read_text(encoding="utf-8"))
    refunds_for_payment = [r for r in data["refunds"] if r["payment_id"] == M1_CAPTURED_PAYMENT]
    assert len(refunds_for_payment) == 1
    assert real_client.get_remaining_refundable_amount(M1_CAPTURED_PAYMENT, MERCHANT_1_ID) == Decimal("500.00")


def test_create_refund_rejects_zero_negative_precision_and_nonexistent_before_confirmation(
    mcp_deps: MCPDependencies,
) -> None:
    issued_tokens: list[str] = []
    real_issue = mcp_deps.confirmation_service.issue_token

    def spy_issue(*args, **kwargs):
        rec = real_issue(*args, **kwargs)
        issued_tokens.append(rec.token)
        return rec

    mcp_deps.confirmation_service.issue_token = spy_issue

    for bad_amount in ("0", "0.00", 0, "-10.00", "-0.01", "10.123", "0.001", "abc"):
        res = execute_create_refund(
            payment_id=M1_CAPTURED_PAYMENT,
            amount=bad_amount,
            deps=mcp_deps,
        )
        assert res.success is False
        assert res.error_code == "INVALID_INPUT"
        assert res.confirmation_token is None
        assert res.status == "ERROR"

    missing = execute_create_refund(
        payment_id="00000000-0000-4000-8000-000000000999",
        amount="100.00",
        deps=mcp_deps,
    )
    assert missing.success is False
    assert missing.error_code == "PAYMENT_NOT_FOUND"
    assert missing.confirmation_token is None
    assert "couldn't find a payment" in missing.message.lower()

    assert issued_tokens == []


def test_create_refund_remaining_refundable_rules_multiple_partial_failed_pending_and_wallet(
    mcp_deps: MCPDependencies,
    tmp_path,
) -> None:
    # Seed:
    # - partial_pid: 10000.00 INR with TWO processed refunds (4000.00 + 3000.00 = 7000.00),
    #   ONE failed refund (1500.00, must NOT be subtracted), and NO pending refunds -> 3000.00 remaining.
    # - pending_pid: 5000.00 INR with ONE processed refund (2000.00) and ONE pending refund (2000.00) -> 1000.00 remaining.
    # - captured_pid: 5000.00 INR with NO prior refunds -> 5000.00 remaining.
    # - refunded_pid: 2000.00 INR already REFUNDED -> 0.00 remaining.
    # Wallet balance is lower (1200.00 INR) to prove wallet balance does not block refundable payment amounts.
    partial_pid = "7409a2f6-517c-4bd8-9498-840d78019983"
    pending_pid = "a1000000-0000-4000-8000-000000000091"
    captured_pid = "a1000000-0000-4000-8000-000000000092"
    refunded_pid = "a1000000-0000-4000-8000-000000000093"
    payments_data = {
        "payments": [
            {
                "payment_id": partial_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "10000.00",
                "currency": "INR",
                "payment_method": "CARD",
                "status": "PARTIALLY_REFUNDED",
                "merchant_reference": "ORD-9090",
                "decline_code": None,
                "card_last_four": "4242",
                "platform_fee": "150.00",
                "created_at": "2026-12-10T10:00:00Z",
                "updated_at": "2026-12-10T10:05:00Z",
            },
            {
                "payment_id": pending_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "5000.00",
                "currency": "INR",
                "payment_method": "CARD",
                "status": "PARTIALLY_REFUNDED",
                "merchant_reference": "ORD-9091",
                "decline_code": None,
                "card_last_four": "4242",
                "platform_fee": "50.00",
                "created_at": "2026-12-10T10:30:00Z",
                "updated_at": "2026-12-10T10:35:00Z",
            },
            {
                "payment_id": captured_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "5000.00",
                "currency": "INR",
                "payment_method": "UPI",
                "status": "CAPTURED",
                "merchant_reference": "ORD-9092",
                "decline_code": None,
                "card_last_four": None,
                "platform_fee": "50.00",
                "created_at": "2026-12-10T11:00:00Z",
                "updated_at": "2026-12-10T11:05:00Z",
            },
            {
                "payment_id": refunded_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "2000.00",
                "currency": "INR",
                "payment_method": "UPI",
                "status": "REFUNDED",
                "merchant_reference": "ORD-9093",
                "decline_code": None,
                "card_last_four": None,
                "platform_fee": "20.00",
                "created_at": "2026-12-10T09:00:00Z",
                "updated_at": "2026-12-10T09:30:00Z",
            },
        ],
        "refunds": [
            {
                "refund_id": "e1000000-0000-4000-8000-000000000090",
                "payment_id": partial_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "4000.00",
                "currency": "INR",
                "status": "PROCESSED",
                "idempotency_key": "seed-partial-1",
                "reason": "Earlier partial refund 1",
                "created_at": "2026-12-10T10:02:00Z",
            },
            {
                "refund_id": "e1000000-0000-4000-8000-000000000091",
                "payment_id": partial_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "3000.00",
                "currency": "INR",
                "status": "PROCESSED",
                "idempotency_key": "seed-partial-2",
                "reason": "Earlier partial refund 2",
                "created_at": "2026-12-10T10:05:00Z",
            },
            {
                "refund_id": "e1000000-0000-4000-8000-000000000092",
                "payment_id": partial_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "1500.00",
                "currency": "INR",
                "status": "FAILED",
                "idempotency_key": "seed-failed-ignored",
                "reason": "Failed attempt must not reduce refundable",
                "created_at": "2026-12-10T10:06:00Z",
            },
            {
                "refund_id": "e1000000-0000-4000-8000-000000000093",
                "payment_id": pending_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "2000.00",
                "currency": "INR",
                "status": "PROCESSED",
                "idempotency_key": "seed-pending-1",
                "reason": "Processed partial",
                "created_at": "2026-12-10T10:32:00Z",
            },
            {
                "refund_id": "e1000000-0000-4000-8000-000000000094",
                "payment_id": pending_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "2000.00",
                "currency": "INR",
                "status": "PENDING",
                "idempotency_key": "seed-pending-2",
                "reason": "Pending reservation",
                "created_at": "2026-12-10T10:35:00Z",
            },
            {
                "refund_id": "e1000000-0000-4000-8000-000000000095",
                "payment_id": refunded_pid,
                "merchant_id": str(MERCHANT_1_ID),
                "amount": "2000.00",
                "currency": "INR",
                "status": "PROCESSED",
                "idempotency_key": "seed-full-9093",
                "reason": "Full refund",
                "created_at": "2026-12-10T09:30:00Z",
            },
        ],
    }
    ledger_data = {
        "accounts": [
            {
                "account_id": "d1000000-0000-4000-8000-000000000001",
                "merchant_id": str(MERCHANT_1_ID),
                "currency": "INR",
                "available_balance": "1200.00",
                "updated_at": "2026-12-10T12:00:00Z",
            }
        ],
        "transactions": [],
    }
    mcp_deps.payment_client.data_file.write_text(json.dumps(payments_data), encoding="utf-8")
    mcp_deps.ledger_client.data_file.write_text(json.dumps(ledger_data), encoding="utf-8")

    # 1. Requesting 5000 on partial_pid (10000 - (4000 + 3000) = 3000 remaining; failed 1500 ignored)
    #    is rejected BEFORE confirmation with exact remaining and already-refunded amounts.
    exceed_remaining = execute_create_refund(
        payment_id=partial_pid,
        amount="5000",
        deps=mcp_deps,
    )
    assert exceed_remaining.success is False
    assert exceed_remaining.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
    assert exceed_remaining.confirmation_token is None
    assert exceed_remaining.message == (
        "This payment has only ₹3,000.00 remaining refundable. "
        "₹7,000.00 has already been refunded. "
        "Your requested refund of ₹5,000.00 exceeds the remaining refundable amount."
    )

    # 2. Requesting 2000 (< 3000 remaining) is allowed to proceed to confirmation.
    below_remaining = execute_create_refund(
        payment_id=partial_pid,
        amount="2000",
        deps=mcp_deps,
    )
    assert below_remaining.success is True
    assert below_remaining.status == "CONFIRMATION_REQUIRED"
    assert below_remaining.amount == "2000.00"
    assert below_remaining.confirmation_token is not None
    assert below_remaining.message == "I can refund ₹2,000.00 for this payment. Would you like me to proceed?"

    # 3. Requesting 3000 (== 3000 remaining) is allowed to proceed to confirmation.
    exact_remaining = execute_create_refund(
        payment_id=partial_pid,
        amount="3000",
        deps=mcp_deps,
    )
    assert exact_remaining.success is True
    assert exact_remaining.status == "CONFIRMATION_REQUIRED"
    assert exact_remaining.amount == "3000.00"
    assert exact_remaining.confirmation_token is not None

    # 4. Pending refund on pending_pid (5000 - 2000 processed - 2000 pending = 1000 remaining):
    #    1500 exceeds 1000 remaining and is rejected before confirmation.
    pending_exceed = execute_create_refund(
        payment_id=pending_pid,
        amount="1500",
        deps=mcp_deps,
    )
    assert pending_exceed.success is False
    assert pending_exceed.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
    assert pending_exceed.confirmation_token is None
    assert "₹1,000" in pending_exceed.message

    # 5. No previous refunds on captured_pid -> full 5000.00 is refundable (ignores lower 1200.00 wallet balance).
    full_captured = execute_create_refund(
        payment_id=captured_pid,
        deps=mcp_deps,
    )
    assert full_captured.success is True
    assert full_captured.status == "CONFIRMATION_REQUIRED"
    assert full_captured.amount == "5000.00"
    assert full_captured.refund_type == "FULL"
    assert full_captured.confirmation_token is not None

    # 6. Already fully refunded payment is rejected immediately.
    already_refunded = execute_create_refund(
        payment_id=refunded_pid,
        amount="100",
        deps=mcp_deps,
    )
    assert already_refunded.success is False
    assert already_refunded.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
    assert already_refunded.confirmation_token is None


def test_create_refund_rejects_when_second_refund_invalidates_pending_amount_and_preserves_idempotency(
    mcp_deps: MCPDependencies,
) -> None:
    # Step 1: Request 1000.00 on 1500.00 CAPTURED payment -> valid confirmation issued.
    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="1000.00",
        deps=mcp_deps,
    )
    assert step1.status == "CONFIRMATION_REQUIRED"
    assert step1.confirmation_token is not None

    # Another refund of 800.00 happens while confirmation is pending (leaving 700.00).
    mcp_deps.payment_client.create_refund(
        M1_CAPTURED_PAYMENT,
        MERCHANT_1_ID,
        Decimal("800.00"),
        idempotency_key="concurrent-other-refund",
    )

    # Step 2 must reject 1000.00 > 700.00 at final execution.
    step2 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert step2.success is False
    assert step2.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
    assert "₹1,000" in step2.message
    assert "₹700" in step2.message

    # Existing PaymentClient idempotency behavior remains intact.
    idem_first = mcp_deps.payment_client.create_refund(
        M1_CAPTURED_PAYMENT,
        MERCHANT_1_ID,
        Decimal("200.00"),
        idempotency_key="idem-check-1",
    )
    idem_replay = mcp_deps.payment_client.create_refund(
        M1_CAPTURED_PAYMENT,
        MERCHANT_1_ID,
        Decimal("200.00"),
        idempotency_key="idem-check-1",
    )
    assert idem_replay.refund_id == idem_first.refund_id


def test_create_refund_conversational_messages_are_human_friendly_and_other_tools_unchanged(
    mcp_deps: MCPDependencies,
) -> None:
    from app.mcp.tools.get_balance import execute_get_balance
    from app.mcp.tools.get_payment_status import execute_get_payment_status
    from app.mcp.tools.list_recent_payments import execute_list_recent_payments

    now = [datetime(2026, 12, 14, 12, 0, 0, tzinfo=timezone.utc)]
    mcp_deps.confirmation_service = InMemoryRefundConfirmationService(
        ttl_seconds=60,
        clock=lambda: now[0],
    )

    # Confirmation message must not leak token, payment UUID, or raw ISO timestamp.
    step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="500.00",
        deps=mcp_deps,
    )
    assert step1.success is True
    assert step1.confirmation_token is not None
    assert step1.confirmation_token not in step1.message
    assert M1_CAPTURED_PAYMENT not in step1.message
    assert "2026-12-14" not in step1.message
    assert "₹500" in step1.message
    assert "proceed" in step1.message.lower()

    # Success message is natural and includes refund reference.
    step2 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1.confirmation_token,
        deps=mcp_deps,
    )
    assert step2.success is True
    assert step2.refund_id is not None
    assert "processed successfully" in step2.message.lower()
    assert "₹500" in step2.message
    assert step2.refund_id in step2.message

    # Expired confirmation message is clear and friendly.
    exp_step1 = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="100.00",
        deps=mcp_deps,
    )
    now[0] = now[0] + timedelta(seconds=61)
    expired = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=exp_step1.confirmation_token,
        deps=mcp_deps,
    )
    assert expired.success is False
    assert expired.error_code == "CONFIRMATION_TOKEN_EXPIRED"
    assert (
        expired.message
        == "Your refund confirmation has expired. Please submit the refund request again if you'd still like to proceed."
    )

    # Other MCP tools' messages remain intact (and get_payment_status reports remaining refundable).
    bal = execute_get_balance(currency="INR", deps=mcp_deps)
    assert bal.message == "Available INR balance is 2128.00."
    pay = execute_get_payment_status(M1_CAPTURED_PAYMENT, deps=mcp_deps)
    assert pay.remaining_refundable_amount == "1000.00"
    assert pay.already_refunded_amount == "500.00"
    assert "₹1,000.00" in (pay.message or "")
    lst = execute_list_recent_payments(limit=2, offset=0, deps=mcp_deps)
    assert lst.message == "Returned 2 payment(s) out of 6 total."


def test_repro_8260_with_5000_refunded_consistent_across_get_payment_status_and_create_refund(
    mcp_deps: MCPDependencies,
) -> None:
    from app.mcp.tools.get_payment_status import execute_get_payment_status

    repro_pid = "7409a2f6-517c-4bd8-9498-840d78019983"
    mcp_deps.payment_client.data_file.write_text(
        json.dumps(
            {
                "payments": [
                    {
                        "payment_id": repro_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "8260.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-7409",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "123.90",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:05:00Z",
                    }
                ],
                "refunds": [
                    {
                        "refund_id": "e1000000-0000-4000-8000-000000007409",
                        "payment_id": repro_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "5000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "seed-7409-1",
                        "reason": "Partial refund",
                        "created_at": "2026-12-10T10:05:00Z",
                    }
                ],
            }
        ),
        encoding="utf-8",
    )

    # 1. get_payment_status reports ₹3,260.00 remaining and ₹5,000.00 already refunded.
    status_res = execute_get_payment_status(repro_pid, mcp_deps)
    assert status_res.success is True
    assert status_res.amount == "8260.00"
    assert status_res.already_refunded_amount == "5000.00"
    assert status_res.remaining_refundable_amount == "3260.00"
    assert (
        "The original payment was ₹8,260.00. You have already received ₹5,000.00 in refunds. "
        "The remaining refundable amount is ₹3,260.00."
    ) in (status_res.message or "")

    # 2. Requesting ₹8,260 is rejected immediately with zero token / pending state.
    reject_res = execute_create_refund(payment_id=repro_pid, amount="8260", deps=mcp_deps)
    assert reject_res.success is False
    assert reject_res.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
    assert reject_res.confirmation_token is None
    assert reject_res.message == (
        "This payment has only ₹3,260.00 remaining refundable. "
        "₹5,000.00 has already been refunded. "
        "Your requested refund of ₹8,260.00 exceeds the remaining refundable amount."
    )
    assert mcp_deps.confirmation_service._records == {}

    # 3. Requesting ₹3,260 (exact remaining) and ₹3,000 (below remaining) are eligible for confirmation
    #    and report the exact same remaining_refundable_amount as get_payment_status.
    exact_res = execute_create_refund(payment_id=repro_pid, amount="3260", deps=mcp_deps)
    assert exact_res.success is True
    assert exact_res.status == "CONFIRMATION_REQUIRED"
    assert exact_res.remaining_refundable_amount == status_res.remaining_refundable_amount
    assert exact_res.confirmation_token is not None

    below_res = execute_create_refund(payment_id=repro_pid, amount="3000", deps=mcp_deps)
    assert below_res.success is True
    assert below_res.status == "CONFIRMATION_REQUIRED"
    assert below_res.remaining_refundable_amount == status_res.remaining_refundable_amount
    assert below_res.confirmation_token is not None


def test_full_refund_captured_partially_refunded_refunded_and_history_unavailable(
    mcp_deps: MCPDependencies,
) -> None:
    import httpx
    from app.clients.payment_client import RestPaymentClient
    from app.mcp.tools.get_payment_status import execute_get_payment_status

    captured_pid = "c1000000-0000-4000-8000-000000000010"
    one_partial_pid = "c1000000-0000-4000-8000-000000000011"
    two_partial_pid = "c1000000-0000-4000-8000-000000000012"
    refunded_pid = "c1000000-0000-4000-8000-000000000013"

    mcp_deps.payment_client.data_file.write_text(
        json.dumps(
            {
                "payments": [
                    {
                        "payment_id": captured_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "CAPTURED",
                        "merchant_reference": "ORD-CAP-10K",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:00:00Z",
                    },
                    {
                        "payment_id": one_partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-PART-8K",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:05:00Z",
                    },
                    {
                        "payment_id": two_partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-PART-6K",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:10:00Z",
                    },
                    {
                        "payment_id": refunded_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "REFUNDED",
                        "merchant_reference": "ORD-REF-0",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:15:00Z",
                    },
                ],
                "refunds": [
                    {
                        "refund_id": "f1000000-0000-4000-8000-000000000001",
                        "payment_id": one_partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "2000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "one-part-1",
                        "reason": "Partial 1",
                        "created_at": "2026-12-10T10:05:00Z",
                    },
                    {
                        "refund_id": "f1000000-0000-4000-8000-000000000002",
                        "payment_id": two_partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "2000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "two-part-1",
                        "reason": "Partial 1",
                        "created_at": "2026-12-10T10:05:00Z",
                    },
                    {
                        "refund_id": "f1000000-0000-4000-8000-000000000003",
                        "payment_id": two_partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "2000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "two-part-2",
                        "reason": "Partial 2",
                        "created_at": "2026-12-10T10:10:00Z",
                    },
                    {
                        "refund_id": "f1000000-0000-4000-8000-000000000004",
                        "payment_id": two_partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "1500.00",
                        "currency": "INR",
                        "status": "FAILED",
                        "idempotency_key": "two-part-failed",
                        "reason": "Failed attempt must be excluded",
                        "created_at": "2026-12-10T10:11:00Z",
                    },
                    {
                        "refund_id": "f1000000-0000-4000-8000-000000000005",
                        "payment_id": refunded_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "full-ref-1",
                        "reason": "Full refund",
                        "created_at": "2026-12-10T10:15:00Z",
                    },
                ],
            }
        ),
        encoding="utf-8",
    )

    # 1. CAPTURED payment of ₹10,000 with no refunds -> ₹10,000.00 refundable.
    cap_status = execute_get_payment_status(captured_pid, mcp_deps)
    assert cap_status.remaining_refundable_amount == "10000.00"
    assert cap_status.already_refunded_amount == "0.00"
    cap_refund = execute_create_refund(payment_id=captured_pid, deps=mcp_deps)
    assert cap_refund.success is True
    assert cap_refund.status == "CONFIRMATION_REQUIRED"
    assert cap_refund.amount == "10000.00"
    assert cap_refund.message == (
        "The total payment was ₹10,000.00 and no refunds have been made yet. "
        "The full refundable amount is ₹10,000.00. Would you like me to proceed with the refund?"
    )

    # 2. PARTIALLY_REFUNDED payment of ₹10,000 with one ₹2,000 refund -> ₹8,000.00 refundable.
    one_status = execute_get_payment_status(one_partial_pid, mcp_deps)
    assert one_status.remaining_refundable_amount == "8000.00"
    assert one_status.already_refunded_amount == "2000.00"
    one_refund = execute_create_refund(payment_id=one_partial_pid, deps=mcp_deps)
    assert one_refund.success is True
    assert one_refund.status == "CONFIRMATION_REQUIRED"
    assert one_refund.amount == "8000.00"
    assert one_refund.message == (
        "The total payment was ₹10,000.00. You have already received ₹2,000.00 in refunds. "
        "The remaining refundable amount is ₹8,000.00. Would you like me to proceed with a refund of ₹8,000.00?"
    )

    # 3. PARTIALLY_REFUNDED payment of ₹10,000 with two ₹2,000 refunds (+ FAILED ₹1,500 excluded) -> ₹6,000.00 refundable.
    two_refund_records = mcp_deps.payment_client.list_payment_refunds(two_partial_pid, MERCHANT_1_ID)
    assert len(two_refund_records) == 3
    two_status = execute_get_payment_status(two_partial_pid, mcp_deps)
    assert two_status.remaining_refundable_amount == "6000.00"
    assert two_status.already_refunded_amount == "4000.00"
    two_refund = execute_create_refund(payment_id=two_partial_pid, deps=mcp_deps)
    assert two_refund.success is True
    assert two_refund.status == "CONFIRMATION_REQUIRED"
    assert two_refund.amount == "6000.00"
    assert two_refund.confirmation_token is not None
    assert two_refund.message == (
        "The total payment was ₹10,000.00. You have already received ₹4,000.00 in refunds. "
        "The remaining refundable amount is ₹6,000.00. Would you like me to proceed with a refund of ₹6,000.00?"
    )

    # Confirming the full refund on two_partial_pid processes exact ₹6,000.00 and transitions payment to REFUNDED.
    two_exec = execute_create_refund(
        payment_id=two_partial_pid,
        confirmation_token=two_refund.confirmation_token,
        deps=mcp_deps,
    )
    assert two_exec.success is True
    assert two_exec.amount == "6000.00"
    after_status = execute_get_payment_status(two_partial_pid, mcp_deps)
    assert after_status.status == "REFUNDED"
    assert after_status.remaining_refundable_amount == "0.00"
    assert after_status.already_refunded_amount == "10000.00"

    # 4. REFUNDED payment -> ₹0 refundable, rejected immediately with zero confirmation created.
    before_tokens = len(mcp_deps.confirmation_service._records)
    ref_res = execute_create_refund(payment_id=refunded_pid, deps=mcp_deps)
    assert ref_res.success is False
    assert ref_res.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
    assert ref_res.confirmation_token is None
    assert ref_res.message == "This payment has already been fully refunded. No additional amount is refundable."
    assert len(mcp_deps.confirmation_service._records) == before_tokens

    # 5. Refund history unavailable (PARTIALLY_REFUNDED with missing refund history) -> explicit error, never ₹0.
    missing_history_pid = "c1000000-0000-4000-8000-000000000014"
    mcp_deps.payment_client.data_file.write_text(
        json.dumps(
            {
                "payments": [
                    {
                        "payment_id": missing_history_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-MISSING-REF",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:10:00Z",
                    }
                ],
                "refunds": [],
            }
        ),
        encoding="utf-8",
    )
    missing_status = execute_get_payment_status(missing_history_pid, mcp_deps)
    assert missing_status.success is False
    assert missing_status.error_code == "REFUND_HISTORY_UNAVAILABLE"

    missing_refund = execute_create_refund(payment_id=missing_history_pid, deps=mcp_deps)
    assert missing_refund.success is False
    assert missing_refund.error_code == "REFUND_HISTORY_UNAVAILABLE"
    assert missing_refund.confirmation_token is None

    # REST adapter calling GET /api/payments/{paymentId}/refunds:
    # - End-to-end tool tests for ₹10,000 payment with two ₹2,000 refunds -> ₹6,000 remaining
    # - Rejects ₹8,000 immediately, allows full refund confirmation for ₹6,000, revalidates on confirm
    # - Empty /refunds on PARTIALLY_REFUNDED fails closed cleanly.
    refunds_state = [
        {
            "refundId": "e9000000-0000-4000-8000-000000000001",
            "paymentId": two_partial_pid,
            "amount": 2000.00,
            "currency": "INR",
            "fee": 0.00,
            "netAmount": 2000.00,
            "createdAt": "2026-12-10T10:05:00Z",
        },
        {
            "refundId": "e9000000-0000-4000-8000-000000000002",
            "paymentId": two_partial_pid,
            "amount": 2000.00,
            "currency": "INR",
            "fee": 0.00,
            "netAmount": 2000.00,
            "createdAt": "2026-12-10T10:10:00Z",
        },
        {
            "refundId": "e9000000-0000-4000-8000-000000000004",
            "paymentId": two_partial_pid,
            "amount": 1500.00,
            "currency": "INR",
            "fee": 0.00,
            "netAmount": 1500.00,
            "status": "FAILED",
            "createdAt": "2026-12-10T10:11:00Z",
        },
    ]
    executed_refund_calls: list[dict] = []

    def rest_full_flow_handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == f"/api/payments/{captured_pid}":
            return httpx.Response(
                200,
                json={
                    "paymentId": captured_pid,
                    "merchantReference": "ORD-REST-CAP",
                    "amount": 10000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "CAPTURED",
                    "fee": 150.00,
                    "createdAt": "2026-12-10T10:00:00Z",
                    "merchantId": str(MERCHANT_1_ID),
                    "updatedAt": "2026-12-10T10:00:00Z",
                },
            )
        if request.url.path == f"/api/payments/{one_partial_pid}":
            return httpx.Response(
                200,
                json={
                    "paymentId": one_partial_pid,
                    "merchantReference": "ORD-REST-ONE",
                    "amount": 10000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "PARTIALLY_REFUNDED",
                    "fee": 150.00,
                    "createdAt": "2026-12-10T10:00:00Z",
                    "merchantId": str(MERCHANT_1_ID),
                    "updatedAt": "2026-12-10T10:05:00Z",
                },
            )
        if request.url.path == f"/api/payments/{one_partial_pid}/refunds":
            return httpx.Response(
                200,
                json=[
                    {
                        "refundId": "e9000000-0000-4000-8000-000000000010",
                        "paymentId": one_partial_pid,
                        "amount": 2000.00,
                        "currency": "INR",
                        "fee": 0.00,
                        "netAmount": 2000.00,
                        "createdAt": "2026-12-10T10:05:00Z",
                    }
                ],
            )
        if request.url.path == f"/api/payments/{refunded_pid}":
            return httpx.Response(
                200,
                json={
                    "paymentId": refunded_pid,
                    "merchantReference": "ORD-REST-REF",
                    "amount": 10000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "REFUNDED",
                    "fee": 150.00,
                    "createdAt": "2026-12-10T10:00:00Z",
                    "merchantId": str(MERCHANT_1_ID),
                    "updatedAt": "2026-12-10T10:15:00Z",
                },
            )
        if request.url.path == f"/api/payments/{two_partial_pid}":
            return httpx.Response(
                200,
                json={
                    "paymentId": two_partial_pid,
                    "merchantReference": "ORD-REST-PART",
                    "amount": 10000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "PARTIALLY_REFUNDED",
                    "fee": 150.00,
                    "createdAt": "2026-12-10T10:00:00Z",
                    "merchantId": str(MERCHANT_1_ID),
                    "updatedAt": "2026-12-10T10:10:00Z",
                },
            )
        if request.url.path == f"/api/payments/{two_partial_pid}/refunds":
            return httpx.Response(200, json=list(refunds_state))
        if request.url.path == f"/api/payments/{two_partial_pid}/refund":
            body = json.loads(request.content.decode("utf-8"))
            executed_refund_calls.append(body)
            return httpx.Response(
                200,
                json={
                    "refundId": "e9000000-0000-4000-8000-000000000099",
                    "paymentId": two_partial_pid,
                    "amount": body["amount"],
                    "currency": "INR",
                    "fee": 0.00,
                    "netAmount": body["amount"],
                    "totalRefundedAmount": 10000.00,
                    "remainingRefundableAmount": 0.00,
                    "paymentStatus": "REFUNDED",
                    "createdAt": "2026-12-10T10:15:00Z",
                },
            )
        if request.url.path == f"/api/payments/{missing_history_pid}":
            return httpx.Response(
                200,
                json={
                    "paymentId": missing_history_pid,
                    "merchantReference": "ORD-REST-EMPTY",
                    "amount": 10000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "PARTIALLY_REFUNDED",
                    "fee": 150.00,
                    "createdAt": "2026-12-10T10:00:00Z",
                    "merchantId": str(MERCHANT_1_ID),
                    "updatedAt": "2026-12-10T10:10:00Z",
                },
            )
        if request.url.path == f"/api/payments/{missing_history_pid}/refunds":
            return httpx.Response(200, json=[])
        return httpx.Response(404, json={"code": "PAYMENT_NOT_FOUND", "detail": "Not found"})

    with httpx.Client(transport=httpx.MockTransport(rest_full_flow_handler)) as p_http:
        rest_auth = make_auth_context(MERCHANT_1_ID).model_copy(update={"access_token": "jwt-token-rest"})
        mcp_deps.auth_provider = StaticAuthContextProvider(rest_auth)
        mcp_deps.payment_client = RestPaymentClient("http://localhost:8082", http_client=p_http)

        # REST CAPTURED (no refunds), PARTIALLY_REFUNDED with 1 refund, and REFUNDED assertions:
        rest_cap_status = execute_get_payment_status(captured_pid, mcp_deps)
        assert rest_cap_status.already_refunded_amount == "0.00"
        assert rest_cap_status.remaining_refundable_amount == "10000.00"
        rest_cap_refund = execute_create_refund(payment_id=captured_pid, deps=mcp_deps)
        assert rest_cap_refund.success is True
        assert rest_cap_refund.amount == "10000.00"

        rest_one_status = execute_get_payment_status(one_partial_pid, mcp_deps)
        assert rest_one_status.already_refunded_amount == "2000.00"
        assert rest_one_status.remaining_refundable_amount == "8000.00"

        rest_ref_status = execute_get_payment_status(refunded_pid, mcp_deps)
        assert rest_ref_status.remaining_refundable_amount == "0.00"
        assert "already been fully refunded" in (rest_ref_status.message or "").lower()
        rest_ref_reject = execute_create_refund(payment_id=refunded_pid, deps=mcp_deps)
        assert rest_ref_reject.success is False
        assert rest_ref_reject.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
        assert rest_ref_reject.confirmation_token is None

        # Both get_payment_status and create_refund report ₹6,000.00 remaining & ₹4,000.00 refunded.
        rest_status = execute_get_payment_status(two_partial_pid, mcp_deps)
        assert rest_status.success is True
        assert rest_status.already_refunded_amount == "4000.00"
        assert rest_status.remaining_refundable_amount == "6000.00"

        rest_excess = execute_create_refund(payment_id=two_partial_pid, amount="8000", deps=mcp_deps)
        assert rest_excess.success is False
        assert rest_excess.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
        assert rest_excess.confirmation_token is None

        rest_full = execute_create_refund(payment_id=two_partial_pid, deps=mcp_deps)
        assert rest_full.success is True
        assert rest_full.status == "CONFIRMATION_REQUIRED"
        assert rest_full.amount == "6000.00"
        assert rest_full.remaining_refundable_amount == rest_status.remaining_refundable_amount
        assert rest_full.confirmation_token is not None

        # Simulate an intervening refund between confirmation request and confirmation execution:
        # Step 2 must re-fetch GET /api/payments/{id}/refunds and reject over-refunding.
        refunds_state.append(
            {
                "refundId": "e9000000-0000-4000-8000-000000000003",
                "paymentId": two_partial_pid,
                "amount": 1000.00,
                "currency": "INR",
                "fee": 0.00,
                "netAmount": 1000.00,
                "createdAt": "2026-12-10T10:12:00Z",
            }
        )
        rest_stale_confirm = execute_create_refund(
            payment_id=two_partial_pid,
            confirmation_token=rest_full.confirmation_token,
            deps=mcp_deps,
        )
        assert rest_stale_confirm.success is False
        assert rest_stale_confirm.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
        assert executed_refund_calls == []

        # Valid re-requested remaining refund of ₹5,000.00 confirms and executes.
        rest_new_req = execute_create_refund(payment_id=two_partial_pid, deps=mcp_deps)
        assert rest_new_req.amount == "5000.00"
        rest_exec = execute_create_refund(
            payment_id=two_partial_pid,
            confirmation_token=rest_new_req.confirmation_token,
            deps=mcp_deps,
        )
        assert rest_exec.success is True
        assert executed_refund_calls == [{"amount": 5000.0}]

        # PARTIALLY_REFUNDED with empty /refunds fails closed cleanly.
        empty_rest_status = execute_get_payment_status(missing_history_pid, mcp_deps)
        assert empty_rest_status.success is False
        assert empty_rest_status.error_code == "REFUND_HISTORY_UNAVAILABLE"

        empty_rest_refund = execute_create_refund(payment_id=missing_history_pid, deps=mcp_deps)
        assert empty_rest_refund.success is False
        assert empty_rest_refund.error_code == "REFUND_HISTORY_UNAVAILABLE"
        assert empty_rest_refund.confirmation_token is None
