"""MCP tool authorization tests covering permissions, roles, and merchant scope."""

from pathlib import Path
import shutil
from uuid import UUID

import pytest

from app.auth.auth_context import AuthContext, StaticAuthContextProvider
from app.clients.ledger_client import MockLedgerClient
from app.clients.payment_client import MockPaymentClient
from app.config.settings import Settings
from app.mcp.client import PayLiteMCPClient
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.rag.schemas.query import QueryStatus, RAGQueryResponse, RetrievalSummary
from tests.mcp_helpers import MERCHANT_1_ID, StubQueryService, make_auth_context

ROOT_TOOLS = Path(__file__).resolve().parents[2] / "tools"
P1_CAPTURED = "a1000000-0000-4000-8000-000000000001"
PLATFORM_USER_ID = UUID("99999999-9999-4999-8999-999999999999")


def _build_mcp_client(tmp_path: Path, auth: AuthContext) -> PayLiteMCPClient:
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)

    rag_stub = StubQueryService(
        response=RAGQueryResponse(
            question="Refund policy?",
            answer="Refunds complete within 5 to 7 business days.",
            citations=[],
            retrieval=RetrievalSummary(retrieved_chunks=2, reranked_chunks=1),
            status=QueryStatus.SUCCESS,
        )
    )
    deps = MCPDependencies(
        settings=Settings(mock_data_dir=tools_dir),
        query_service=rag_stub,
        payment_client=MockPaymentClient(tools_dir / "mock_payments.json"),
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=StaticAuthContextProvider(auth),
    )
    server = create_mcp_server(deps=deps)
    return PayLiteMCPClient(transport="in_memory", server=server)


@pytest.mark.asyncio
async def test_mcp_tools_enforce_permissions_per_role(tmp_path: Path) -> None:
    staff_auth = AuthContext(
        user_id=UUID("99999999-9999-4999-8999-999999999902"),
        merchant_id=MERCHANT_1_ID,
        role="MERCHANT_STAFF",
        permissions=["PAYMENT_CREATE", "PAYMENT_READ", "ASSISTANT_USE"],
    )
    async with _build_mcp_client(tmp_path / "staff", staff_auth) as client:
        assert (await client.call_tool("search_policies", {"query": "Refund policy?"})).success is True
        assert (await client.call_tool("get_payment_status", {"payment_id": P1_CAPTURED})).success is True
        assert (await client.call_tool("list_recent_payments", {"limit": 2, "offset": 0})).success is True
        assert (await client.call_tool("get_balance", {"currency": "INR"})).error_code == "PERMISSION_DENIED"
        assert (
            await client.call_tool("create_refund", {"payment_id": P1_CAPTURED, "amount": "50.00"})
        ).error_code == "PERMISSION_DENIED"

    empty_auth = make_auth_context(MERCHANT_1_ID, permissions=[])
    async with _build_mcp_client(tmp_path / "empty", empty_auth) as client:
        assert (await client.call_tool("search_policies", {"query": "Refund policy?"})).success is True
        assert (await client.call_tool("get_payment_status", {"payment_id": P1_CAPTURED})).error_code == "PERMISSION_DENIED"
        assert (await client.call_tool("list_recent_payments", {})).error_code == "PERMISSION_DENIED"
        assert (await client.call_tool("get_balance", {})).error_code == "PERMISSION_DENIED"
        assert (await client.call_tool("create_refund", {"payment_id": P1_CAPTURED})).error_code == "PERMISSION_DENIED"


@pytest.mark.asyncio
async def test_platform_admin_null_merchant_scope_cannot_access_merchant_tools(
    tmp_path: Path,
) -> None:
    platform_auth = AuthContext(
        user_id=PLATFORM_USER_ID,
        merchant_id=None,
        role="PLATFORM_ADMIN",
        permissions=["MERCHANT_READ", "LEDGER_READ", "PAYMENT_READ", "REFUND_CREATE"],
    )
    async with _build_mcp_client(tmp_path, platform_auth) as client:
        assert (await client.call_tool("search_policies", {"query": "Refund policy?"})).success is True

        for tool_name, args in (
            ("get_payment_status", {"payment_id": P1_CAPTURED}),
            ("list_recent_payments", {"limit": 5, "offset": 0}),
            ("get_balance", {"currency": "INR"}),
            ("create_refund", {"payment_id": P1_CAPTURED, "amount": "10.00"}),
        ):
            res = await client.call_tool(tool_name, args)
            assert res.success is False
            assert res.error_code == "MERCHANT_SCOPE_REQUIRED"
