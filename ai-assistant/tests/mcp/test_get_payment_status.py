"""Tests for the `get_payment_status` MCP tool."""

from decimal import Decimal

from app.auth.auth_context import StaticAuthContextProvider
from app.clients.exceptions import MockDataError
from app.mcp.dependencies import MCPDependencies
from app.mcp.tools.create_refund import execute_create_refund
from app.mcp.tools.get_payment_status import execute_get_payment_status
from tests.mcp_helpers import MERCHANT_1_ID, MERCHANT_2_ID, make_auth_context

M1_CAPTURED_PAYMENT = "a1000000-0000-4000-8000-000000000001"
M2_CAPTURED_PAYMENT = "b2000000-0000-4000-8000-000000000001"


def test_get_payment_status_existing_payment(mcp_deps: MCPDependencies) -> None:
    res = execute_get_payment_status(M1_CAPTURED_PAYMENT, mcp_deps)

    assert res.success is True
    assert res.payment_id == M1_CAPTURED_PAYMENT
    assert res.status == "CAPTURED"
    assert res.amount == "1500.00"
    assert res.currency == "INR"
    assert res.masked_card == "****4242"
    assert res.created_at is not None
    assert res.updated_at is not None


def test_get_payment_status_nonexistent_and_invalid_id(mcp_deps: MCPDependencies) -> None:
    missing = execute_get_payment_status("00000000-0000-4000-8000-000000000999", mcp_deps)
    assert missing.success is False
    assert missing.error_code == "PAYMENT_NOT_FOUND"

    bad_uuid = execute_get_payment_status("not-a-uuid", mcp_deps)
    assert bad_uuid.success is False
    assert bad_uuid.error_code == "INVALID_REQUEST"


def test_get_payment_status_enforces_merchant_isolation(mcp_deps: MCPDependencies) -> None:
    # Current AuthContext is Merchant 1; accessing Merchant 2's payment must be denied.
    res = execute_get_payment_status(M2_CAPTURED_PAYMENT, mcp_deps)
    assert res.success is False
    assert res.error_code == "MERCHANT_ACCESS_DENIED"
    assert res.amount is None

    # Switching AuthContext to Merchant 2 allows reading Merchant 2's payment.
    mcp_deps.auth_provider = StaticAuthContextProvider(make_auth_context(MERCHANT_2_ID))
    allowed = execute_get_payment_status(M2_CAPTURED_PAYMENT, mcp_deps)
    assert allowed.success is True
    assert allowed.payment_id == M2_CAPTURED_PAYMENT


def test_get_payment_status_handles_backend_failure_safely(mcp_deps: MCPDependencies) -> None:
    class BrokenPaymentClient:
        def get_payment_status(self, *args, **kwargs):
            raise MockDataError("Mock file missing at C:/secret/path/mock_payments.json")

    mcp_deps.payment_client = BrokenPaymentClient()
    res = execute_get_payment_status(M1_CAPTURED_PAYMENT, mcp_deps)
    assert res.success is False
    assert res.error_code == "MOCK_DATA_ERROR"
    assert "C:/secret/path" not in (res.message or "")


def test_get_payment_status_reflects_partial_and_full_refunds(
    mcp_deps: MCPDependencies,
) -> None:
    initial = execute_get_payment_status(M1_CAPTURED_PAYMENT, mcp_deps)
    assert initial.success is True
    assert initial.status == "CAPTURED"
    assert initial.amount == "1500.00"

    # Partial refund of 600.00 INR
    step1_partial = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        amount="600.00",
        deps=mcp_deps,
    )
    assert step1_partial.confirmation_token is not None
    partial_exec = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1_partial.confirmation_token,
        deps=mcp_deps,
    )
    assert partial_exec.success is True
    assert partial_exec.status == "PROCESSED"

    after_partial = execute_get_payment_status(M1_CAPTURED_PAYMENT, mcp_deps)
    assert after_partial.success is True
    assert after_partial.status == "PARTIALLY_REFUNDED"
    assert after_partial.amount == "1500.00"
    assert (
        mcp_deps.payment_client.get_remaining_refundable_amount(
            M1_CAPTURED_PAYMENT, MERCHANT_1_ID
        )
        == Decimal("900.00")
    )

    # Full remaining refund of 900.00 INR
    step1_rest = execute_create_refund(payment_id=M1_CAPTURED_PAYMENT, deps=mcp_deps)
    assert step1_rest.amount == "900.00"
    assert step1_rest.confirmation_token is not None
    rest_exec = execute_create_refund(
        payment_id=M1_CAPTURED_PAYMENT,
        confirmation_token=step1_rest.confirmation_token,
        deps=mcp_deps,
    )
    assert rest_exec.success is True

    after_full = execute_get_payment_status(M1_CAPTURED_PAYMENT, mcp_deps)
    assert after_full.success is True
    assert after_full.status == "REFUNDED"
    assert (
        mcp_deps.payment_client.get_remaining_refundable_amount(
            M1_CAPTURED_PAYMENT, MERCHANT_1_ID
        )
        == Decimal("0.00")
    )
