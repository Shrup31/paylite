"""Integration tests for PayLite MCPServer registration, schemas, execution, and FastAPI mount."""

import json

from fastapi.testclient import TestClient
from mcp.server.mcpserver.exceptions import ToolError
import pytest

from app.main import create_app
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import REGISTERED_TOOL_NAMES, create_mcp_server
from app.rag.schemas.query import QueryStatus, RAGQueryResponse, RetrievalSummary
from tests.mcp_helpers import StubQueryService


@pytest.mark.asyncio
async def test_mcp_server_registers_exactly_five_tools_and_executes(
    mcp_deps: MCPDependencies,
) -> None:
    server = create_mcp_server(deps=mcp_deps)
    tools = await server.list_tools()

    tool_names = [t.name for t in tools]
    assert len(tool_names) == 5
    assert set(tool_names) == set(REGISTERED_TOOL_NAMES)

    # None of the five public tool schemas may accept merchant_id directly.
    for tool in tools:
        assert tool.description and len(tool.description.strip()) > 10
        props = tool.input_schema.get("properties", {})
        assert "merchant_id" not in props

    # Execute get_balance through MCPServer.call_tool
    bal_result = await server.call_tool("get_balance", {"currency": "INR"})
    assert bal_result.is_error is False
    bal_payload = json.loads(bal_result.content[0].text)
    assert bal_payload["success"] is True
    assert bal_payload["balance"] == "2128.00"
    assert bal_payload["currency"] == "INR"

    # Execute get_payment_status (not found -> structured success=False error payload)
    missing_res = await server.call_tool(
        "get_payment_status",
        {"payment_id": "00000000-0000-4000-8000-000000000999"},
    )
    missing_payload = json.loads(missing_res.content[0].text)
    assert missing_payload["success"] is False
    assert missing_payload["error_code"] == "PAYMENT_NOT_FOUND"

    # Execute two-step create_refund through MCPServer.call_tool
    step1_res = await server.call_tool(
        "create_refund",
        {"payment_id": "a1000000-0000-4000-8000-000000000001", "amount": "250.00"},
    )
    step1_payload = json.loads(step1_res.content[0].text)
    assert step1_payload["status"] == "CONFIRMATION_REQUIRED"
    token = step1_payload["confirmation_token"]

    step2_res = await server.call_tool(
        "create_refund",
        {
            "payment_id": "a1000000-0000-4000-8000-000000000001",
            "confirmation_token": token,
        },
    )
    step2_payload = json.loads(step2_res.content[0].text)
    assert step2_payload["success"] is True
    assert step2_payload["status"] == "PROCESSED"
    assert step2_payload["amount"] == "250.00"


def test_fastapi_preserves_rag_health_and_mounts_mcp_endpoint(
    mcp_deps: MCPDependencies,
) -> None:
    stub_rag = StubQueryService(
        response=RAGQueryResponse(
            question="What is the fee?",
            answer="The standard fee is 1.5%.",
            citations=[],
            retrieval=RetrievalSummary(retrieved_chunks=2, reranked_chunks=1),
            status=QueryStatus.SUCCESS,
        )
    )
    mcp_deps._query_service = stub_rag
    app = create_app(warmup=False, query_service=stub_rag, mcp_dependencies=mcp_deps)

    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        health = client.get("/health")
        assert health.status_code == 200
        assert health.json()["status"] == "ok"

        rag = client.post("/api/v1/rag/query", json={"question": "What is the fee?"})
        assert rag.status_code == 200
        assert rag.json()["answer"] == "The standard fee is 1.5%."

        # Verify mounted Streamable HTTP /mcp endpoint responds to MCP initialize & tools/list
        headers = {
            "Accept": "application/json, text/event-stream",
            "Content-Type": "application/json",
        }
        init_resp = client.post(
            "/mcp/",
            headers=headers,
            json={
                "jsonrpc": "2.0",
                "id": 1,
                "method": "initialize",
                "params": {
                    "protocolVersion": "2025-03-26",
                    "capabilities": {},
                    "clientInfo": {"name": "pytest-mcp-client", "version": "1.0"},
                },
            },
        )
        assert init_resp.status_code == 200
        assert "result" in init_resp.json()

        list_resp = client.post(
            "/mcp/",
            headers=headers,
            json={"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}},
        )
        assert list_resp.status_code == 200
        listed_names = [t["name"] for t in list_resp.json()["result"]["tools"]]
        assert set(listed_names) == set(REGISTERED_TOOL_NAMES)


@pytest.mark.asyncio
async def test_mcp_tool_missing_required_arguments_rejected_without_backend_calls(
    mcp_deps: MCPDependencies,
) -> None:
    payment_calls: list[str] = []
    real_payment_client = mcp_deps.payment_client

    class SpyPaymentClient:
        def __getattr__(self, name: str):
            return getattr(real_payment_client, name)

        def get_payment_status(self, *args, **kwargs):
            payment_calls.append("get_payment_status")
            return real_payment_client.get_payment_status(*args, **kwargs)

        def create_refund(self, *args, **kwargs):
            payment_calls.append("create_refund")
            return real_payment_client.create_refund(*args, **kwargs)

    stub_rag = StubQueryService()
    mcp_deps.payment_client = SpyPaymentClient()
    mcp_deps._query_service = stub_rag
    server = create_mcp_server(deps=mcp_deps)

    for tool_name in ("search_policies", "get_payment_status", "create_refund"):
        with pytest.raises(ToolError) as exc_info:
            await server.call_tool(tool_name, {})
        assert "Field required" in str(exc_info.value)

    assert payment_calls == []
    assert stub_rag.calls == []


@pytest.mark.asyncio
async def test_mcp_tool_unexpected_arguments_behavior(
    mcp_deps: MCPDependencies,
) -> None:
    payment_calls: list[str] = []
    real_payment_client = mcp_deps.payment_client

    class SpyPaymentClient:
        def __getattr__(self, name: str):
            return getattr(real_payment_client, name)

        def get_payment_status(self, *args, **kwargs):
            payment_calls.append("get_payment_status")
            return real_payment_client.get_payment_status(*args, **kwargs)

    mcp_deps.payment_client = SpyPaymentClient()
    server = create_mcp_server(deps=mcp_deps)

    # Extra argument alongside valid required field: Pydantic ignores extra keys safely without crashing.
    ok_res = await server.call_tool(
        "get_payment_status",
        {
            "payment_id": "a1000000-0000-4000-8000-000000000001",
            "unexpected_arg": "ignored",
        },
    )
    ok_payload = json.loads(ok_res.content[0].text)
    assert ok_payload["success"] is True
    assert len(payment_calls) == 1

    # Passing merchant_id as an unexpected argument to get_balance cannot override AuthContext (Merchant 1).
    bal_res = await server.call_tool(
        "get_balance",
        {"merchant_id": "22222222-2222-4222-8222-222222222222"},
    )
    bal_payload = json.loads(bal_res.content[0].text)
    assert bal_payload["success"] is True
    assert bal_payload["merchant_id"] == "11111111-1111-4111-8111-111111111111"
    assert bal_payload["balance"] == "2128.00"

    # Unexpected argument alone without required field is rejected and triggers no backend call.
    with pytest.raises(ToolError):
        await server.call_tool("get_payment_status", {"unexpected_only": "value"})
    assert len(payment_calls) == 1


def test_http_jsonrpc_mcp_protocol_tool_invocation_and_invalid_requests(
    mcp_deps: MCPDependencies,
) -> None:
    stub_rag = StubQueryService()
    mcp_deps._query_service = stub_rag
    app = create_app(warmup=False, query_service=stub_rag, mcp_dependencies=mcp_deps)

    headers = {
        "Accept": "application/json, text/event-stream",
        "Content-Type": "application/json",
    }
    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        init_resp = client.post(
            "/mcp/",
            headers=headers,
            json={
                "jsonrpc": "2.0",
                "id": 1,
                "method": "initialize",
                "params": {
                    "protocolVersion": "2025-03-26",
                    "capabilities": {},
                    "clientInfo": {"name": "protocol-test", "version": "1.0"},
                },
            },
        )
        assert init_resp.status_code == 200
        assert "result" in init_resp.json()

        # Invoke get_balance over Streamable HTTP JSON-RPC tools/call
        call_resp = client.post(
            "/mcp/",
            headers=headers,
            json={
                "jsonrpc": "2.0",
                "id": 2,
                "method": "tools/call",
                "params": {"name": "get_balance", "arguments": {"currency": "INR"}},
            },
        )
        assert call_resp.status_code == 200
        call_body = call_resp.json()
        assert call_body["result"]["isError"] is False
        tool_output = json.loads(call_body["result"]["content"][0]["text"])
        assert tool_output["success"] is True
        assert tool_output["balance"] == "2128.00"

        # Invalid tool call (missing required parameter) returns structured MCP error response
        bad_args_resp = client.post(
            "/mcp/",
            headers=headers,
            json={
                "jsonrpc": "2.0",
                "id": 3,
                "method": "tools/call",
                "params": {"name": "get_payment_status", "arguments": {}},
            },
        )
        assert bad_args_resp.status_code == 200
        bad_args_body = bad_args_resp.json()
        assert bad_args_body["result"]["isError"] is True

        # Unknown JSON-RPC method returns a valid JSON-RPC error payload
        bad_method_resp = client.post(
            "/mcp/",
            headers=headers,
            json={"jsonrpc": "2.0", "id": 4, "method": "unknown/method", "params": {}},
        )
        assert bad_method_resp.status_code == 200
        assert "error" in bad_method_resp.json()
