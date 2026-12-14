"""Tests for the `get_balance` MCP tool."""

from app.auth.auth_context import StaticAuthContextProvider
from app.clients.exceptions import MockDataError
from app.mcp.dependencies import MCPDependencies
from app.mcp.tools.get_balance import execute_get_balance
from tests.mcp_helpers import MERCHANT_1_ID, MERCHANT_2_ID, MERCHANT_3_ID, make_auth_context


def test_get_balance_existing_merchant_and_currencies(mcp_deps: MCPDependencies) -> None:
    inr = execute_get_balance(currency="INR", deps=mcp_deps)
    assert inr.success is True
    assert inr.merchant_id == str(MERCHANT_1_ID)
    assert inr.balance == "2128.00"
    assert inr.currency == "INR"

    usd = execute_get_balance(currency="USD", deps=mcp_deps)
    assert usd.success is True
    assert usd.balance == "117.60"
    assert usd.currency == "USD"


def test_get_balance_merchant_isolation(mcp_deps: MCPDependencies) -> None:
    mcp_deps.auth_provider = StaticAuthContextProvider(make_auth_context(MERCHANT_2_ID))
    m2_inr = execute_get_balance(currency="INR", deps=mcp_deps)
    assert m2_inr.success is True
    assert m2_inr.merchant_id == str(MERCHANT_2_ID)
    assert m2_inr.balance == "4137.00"

    # Merchant 3 has no USD account and cannot see Merchant 1 or 2's USD balances.
    mcp_deps.auth_provider = StaticAuthContextProvider(make_auth_context(MERCHANT_3_ID))
    m3_usd = execute_get_balance(currency="USD", deps=mcp_deps)
    assert m3_usd.success is False
    assert m3_usd.error_code == "LEDGER_ACCOUNT_NOT_FOUND"


def test_get_balance_handles_ledger_failure_safely(mcp_deps: MCPDependencies) -> None:
    class BrokenLedgerClient:
        def get_balance(self, *args, **kwargs):
            raise MockDataError("Ledger file unreadable at C:/internal/mock_ledger.json")

    mcp_deps.ledger_client = BrokenLedgerClient()
    res = execute_get_balance(currency="INR", deps=mcp_deps)
    assert res.success is False
    assert res.error_code == "MOCK_DATA_ERROR"
    assert "C:/internal" not in (res.message or "")
