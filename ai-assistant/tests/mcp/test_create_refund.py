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
