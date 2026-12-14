"""Tests for PayLiteMCPClient transport, discovery, invocation, and error handling."""

from pathlib import Path
import shutil

import pytest

from app.auth.auth_context import StaticAuthContextProvider
from app.clients.ledger_client import MockLedgerClient
from app.clients.payment_client import MockPaymentClient
from app.config.settings import Settings
from app.mcp.client import (
    MCPConnectionError,
    MCPToolExecutionError,
    MCPUnknownToolError,
    PayLiteMCPClient,
)
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import REGISTERED_TOOL_NAMES, create_mcp_server
from tests.mcp_helpers import MERCHANT_1_ID, StubQueryService, make_auth_context

ROOT_TOOLS = Path(__file__).resolve().parents[2] / "tools"


@pytest.fixture()
def in_memory_mcp_client(tmp_path: Path) -> PayLiteMCPClient:
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)

    deps = MCPDependencies(
        settings=Settings(mock_data_dir=tools_dir),
        query_service=StubQueryService(),
        payment_client=MockPaymentClient(tools_dir / "mock_payments.json"),
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=StaticAuthContextProvider(make_auth_context(MERCHANT_1_ID)),
    )
    server = create_mcp_server(deps=deps)
    return PayLiteMCPClient(transport="in_memory", server=server)


@pytest.mark.asyncio
async def test_mcp_client_discovers_tools_and_invokes_successfully(
    in_memory_mcp_client: PayLiteMCPClient,
) -> None:
    async with in_memory_mcp_client as client:
        tools = await client.list_tools()
        names = {t.name for t in tools}
        assert names == set(REGISTERED_TOOL_NAMES)
        for tool in tools:
            assert "merchant_id" not in tool.input_schema.get("properties", {})

        bal_res = await client.call_tool("get_balance", {"currency": "INR"})
        assert bal_res.success is True
        assert bal_res.data["balance"] == "2128.00"
        assert bal_res.data["currency"] == "INR"

        pay_res = await client.call_tool(
            "get_payment_status",
            {"payment_id": "a1000000-0000-4000-8000-000000000001"},
        )
        assert pay_res.success is True
        assert pay_res.data["status"] == "CAPTURED"

    # Session cleanup verified after exiting context manager.
    assert in_memory_mcp_client._client is None
    assert in_memory_mcp_client._discovered_tools == {}


@pytest.mark.asyncio
async def test_mcp_client_rejects_unknown_tools_and_identity_overrides(
    in_memory_mcp_client: PayLiteMCPClient,
) -> None:
    async with in_memory_mcp_client as client:
        with pytest.raises(MCPUnknownToolError):
            await client.call_tool("nonexistent_tool", {})

        with pytest.raises(MCPToolExecutionError):
            await client.call_tool(
                "get_balance",
                {"merchant_id": "22222222-2222-4222-8222-222222222222"},
            )


@pytest.mark.asyncio
async def test_mcp_client_handles_connection_failure() -> None:
    missing_server_client = PayLiteMCPClient(transport="in_memory", server=None)
    with pytest.raises(MCPConnectionError):
        await missing_server_client.connect()

    unreachable_http_client = PayLiteMCPClient(
        transport="streamable-http",
        server_url="http://127.0.0.1:59999/mcp/",
        timeout=1.0,
    )
    with pytest.raises(MCPConnectionError):
        await unreachable_http_client.list_tools()


@pytest.mark.asyncio
async def test_mcp_client_stdio_transport_discovers_and_executes() -> None:
    stdio_client = PayLiteMCPClient(transport="stdio", timeout=15.0)
    async with stdio_client as client:
        tools = await client.list_tools()
        assert {t.name for t in tools} == set(REGISTERED_TOOL_NAMES)

        bal_res = await client.call_tool("get_balance", {"currency": "INR"})
        assert bal_res.success is True
        assert bal_res.data["balance"] == "2128.00"
