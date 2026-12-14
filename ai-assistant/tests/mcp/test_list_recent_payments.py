"""Tests for the `list_recent_payments` MCP tool."""

from app.auth.auth_context import StaticAuthContextProvider
from app.mcp.dependencies import MCPDependencies
from app.mcp.tools.list_recent_payments import execute_list_recent_payments
from tests.mcp_helpers import MERCHANT_2_ID, make_auth_context


def test_list_recent_payments_default_and_custom_pagination(mcp_deps: MCPDependencies) -> None:
    default_res = execute_list_recent_payments(deps=mcp_deps)
    assert default_res.success is True
    assert default_res.total == 6
    assert len(default_res.payments) == 6
    assert default_res.limit == 10
    assert default_res.offset == 0

    # Custom pagination with non-zero offset (including unaligned offset=1, limit=2)
    page_res = execute_list_recent_payments(limit=2, offset=1, deps=mcp_deps)
    assert page_res.success is True
    assert len(page_res.payments) == 2
    assert page_res.payments[0].payment_id == default_res.payments[1].payment_id
    assert page_res.payments[1].payment_id == default_res.payments[2].payment_id


def test_list_recent_payments_status_filter_and_empty_result(mcp_deps: MCPDependencies) -> None:
    failed = execute_list_recent_payments(limit=10, offset=0, status="FAILED", deps=mcp_deps)
    assert failed.success is True
    assert failed.total == 1
    assert failed.payments[0].status == "FAILED"
    assert failed.payments[0].decline_code == "INSUFFICIENT_FUNDS"

    # Merchant 1 has no CREATED payments in mock_payments.json.
    empty = execute_list_recent_payments(limit=10, offset=0, status="CREATED", deps=mcp_deps)
    assert empty.success is True
    assert empty.total == 0
    assert empty.payments == []
    assert "No payments" in (empty.message or "")


def test_list_recent_payments_merchant_isolation(mcp_deps: MCPDependencies) -> None:
    m1_ids = {p.payment_id for p in execute_list_recent_payments(deps=mcp_deps).payments}

    mcp_deps.auth_provider = StaticAuthContextProvider(make_auth_context(MERCHANT_2_ID))
    m2_res = execute_list_recent_payments(deps=mcp_deps)
    m2_ids = {p.payment_id for p in m2_res.payments}

    assert m2_res.total == 4
    assert m1_ids.isdisjoint(m2_ids)


def test_list_recent_payments_invalid_pagination(mcp_deps: MCPDependencies) -> None:
    bad_limit = execute_list_recent_payments(limit=0, offset=0, deps=mcp_deps)
    assert bad_limit.success is False
    assert bad_limit.error_code == "INVALID_INPUT"

    bad_offset = execute_list_recent_payments(limit=10, offset=-1, deps=mcp_deps)
    assert bad_offset.success is False
    assert bad_offset.error_code == "INVALID_INPUT"
