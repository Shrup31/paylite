"""FastAPI Chat API endpoint unit and end-to-end integration tests with RS256 JWT auth."""

from pathlib import Path
import shutil

from fastapi.testclient import TestClient

from app.agent.agent import PayLiteAgent
from app.agent.conversation_manager import InMemoryConversationManager
from app.agent.tool_selector import AgentDecision
from app.auth.auth_context import RequestScopedAuthContextProvider
from app.auth.jwt_handler import JWTVerifier
from app.clients.ledger_client import MockLedgerClient
from app.clients.payment_client import MockPaymentClient
from app.config.settings import Settings
from app.llm.llm_client import LLMConnectionError, LLMTimeoutError
from app.main import create_app
from app.mcp.client import MCPConnectionError, PayLiteMCPClient
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.services.chat_service import ChatService
from tests.auth_helpers import generate_rsa_keypair, issue_test_jwt, write_public_pem
from tests.mcp_helpers import MERCHANT_1_ID, MERCHANT_2_ID, StubQueryService

ROOT_TOOLS = Path(__file__).resolve().parents[2] / "tools"


class MockOllamaAgentClient:
    def __init__(self, decisions: list[AgentDecision] | None = None, exc: Exception | None = None) -> None:
        self._decisions = list(decisions or [])
        self._exc = exc
        self._idx = 0

    def chat_structured(self, messages, schema_model, **kwargs):
        if self._exc is not None:
            raise self._exc
        d = self._decisions[min(self._idx, len(self._decisions) - 1)]
        self._idx += 1
        return d

    def close(self) -> None:
        pass


def _make_chat_app(tmp_path: Path, llm_client, *, mcp_client_override=None):
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)

    keypair = generate_rsa_keypair()
    pub_pem = write_public_pem(tmp_path / "public.pem", keypair)
    settings = Settings(mock_data_dir=tools_dir, jwt_public_key_path=pub_pem)
    verifier = JWTVerifier.from_settings(settings)

    auth_provider = RequestScopedAuthContextProvider()
    deps = MCPDependencies(
        settings=settings,
        query_service=StubQueryService(),
        payment_client=MockPaymentClient(tools_dir / "mock_payments.json"),
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=auth_provider,
    )
    server = create_mcp_server(deps=deps)
    mcp_client = mcp_client_override or PayLiteMCPClient(transport="in_memory", server=server)
    conv_manager = InMemoryConversationManager(history_limit=20)
    agent = PayLiteAgent(
        llm_client=llm_client,
        mcp_client=mcp_client,
        conversation_manager=conv_manager,
    )
    chat_service = ChatService(
        agent=agent,
        conversation_manager=conv_manager,
        auth_provider=auth_provider,
    )
    app = create_app(
        settings=settings,
        warmup=False,
        query_service=StubQueryService(),
        mcp_dependencies=deps,
        chat_service=chat_service,
        jwt_verifier=verifier,
    )
    return app, keypair, mcp_client


def test_chat_api_end_to_end_balance_history_and_refund_confirmation(tmp_path: Path) -> None:
    p1 = "a1000000-0000-4000-8000-000000000001"
    llm = MockOllamaAgentClient(
        decisions=[
            AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
            AgentDecision(action="final_response", response="Your INR balance is 2128.00."),
            AgentDecision(
                action="tool_call",
                tool_name="create_refund",
                arguments={"payment_id": p1, "amount": "400.00"},
            ),
            AgentDecision(action="final_response", response="Please confirm refunding 400.00 INR."),
            AgentDecision(
                action="tool_call",
                tool_name="create_refund",
                arguments={"payment_id": p1},
            ),
        ]
    )
    app, keypair, _ = _make_chat_app(tmp_path, llm)
    m1_headers = {"Authorization": f"Bearer {issue_test_jwt(keypair, merchant_id=MERCHANT_1_ID)}"}
    m2_headers = {"Authorization": f"Bearer {issue_test_jwt(keypair, merchant_id=MERCHANT_2_ID)}"}

    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        r1 = client.post("/api/v1/chat", json={"message": "What is my balance?"}, headers=m1_headers)
        assert r1.status_code == 200
        body1 = r1.json()
        assert body1["success"] is True
        assert body1["tool_calls"] == [{"tool_name": "get_balance", "status": "success"}]
        assert "2128.00" in body1["message"]
        conv_id = body1["conversation_id"]

        r2 = client.post(
            "/api/v1/chat",
            json={"message": f"Refund 400 INR on {p1}", "conversation_id": conv_id},
            headers=m1_headers,
        )
        assert r2.status_code == 200
        body2 = r2.json()
        assert body2["pending_refund"]["amount"] == "400.00"
        assert body2["tool_calls"] == [{"tool_name": "create_refund", "status": "confirmation_required"}]

        r3 = client.post(
            "/api/v1/chat",
            json={"message": "Yes, confirm the refund", "conversation_id": conv_id},
            headers=m1_headers,
        )
        assert r3.status_code == 200
        body3 = r3.json()
        assert body3["success"] is True
        assert body3["pending_refund"] is None
        assert body3["tool_calls"] == [{"tool_name": "create_refund", "status": "success"}]

        hist = client.get(f"/api/v1/chat/history/{conv_id}", headers=m1_headers)
        assert hist.status_code == 200
        assert hist.json()["merchant_id"] == str(MERCHANT_1_ID)
        assert len(hist.json()["messages"]) >= 6

        denied_hist = client.get(f"/api/v1/chat/history/{conv_id}", headers=m2_headers)
        assert denied_hist.status_code == 403
        denied_post = client.post(
            "/api/v1/chat",
            json={"message": "Hi", "conversation_id": conv_id},
            headers=m2_headers,
        )
        assert denied_post.status_code == 403


def test_chat_api_validation_and_infrastructure_error_responses(tmp_path: Path) -> None:
    app_ok, kp_ok, _ = _make_chat_app(tmp_path / "ok", MockOllamaAgentClient())
    ok_headers = {"Authorization": f"Bearer {issue_test_jwt(kp_ok, merchant_id=MERCHANT_1_ID)}"}
    with TestClient(app_ok, base_url="http://127.0.0.1:8000") as client:
        assert client.post("/api/v1/chat", json={"message": "   "}, headers=ok_headers).status_code == 422
        assert (
            client.post(
                "/api/v1/chat",
                json={"message": "hi", "conversation_id": "bad"},
                headers=ok_headers,
            ).status_code
            == 422
        )
        assert (
            client.post(
                "/api/v1/chat",
                json={"message": "hi", "conversation_id": "00000000-0000-4000-8000-000000000999"},
                headers=ok_headers,
            ).status_code
            == 404
        )
        assert client.get("/api/v1/chat/history/bad", headers=ok_headers).status_code == 422

    app_llm_down, kp_down, _ = _make_chat_app(
        tmp_path / "llm_down",
        MockOllamaAgentClient(exc=LLMConnectionError("Ollama unreachable")),
    )
    down_headers = {"Authorization": f"Bearer {issue_test_jwt(kp_down, merchant_id=MERCHANT_1_ID)}"}
    with TestClient(app_llm_down, base_url="http://127.0.0.1:8000") as client:
        assert (
            client.post("/api/v1/chat", json={"message": "What is my balance?"}, headers=down_headers).status_code
            == 503
        )

    app_llm_timeout, kp_to, _ = _make_chat_app(
        tmp_path / "llm_to",
        MockOllamaAgentClient(exc=LLMTimeoutError("Timed out")),
    )
    to_headers = {"Authorization": f"Bearer {issue_test_jwt(kp_to, merchant_id=MERCHANT_1_ID)}"}
    with TestClient(app_llm_timeout, base_url="http://127.0.0.1:8000") as client:
        assert (
            client.post("/api/v1/chat", json={"message": "What is my balance?"}, headers=to_headers).status_code
            == 504
        )

    class DownMCPClient:
        async def list_tools(self, **kwargs):
            raise MCPConnectionError("MCP server unreachable")

    app_mcp_down, kp_mcp, _ = _make_chat_app(
        tmp_path / "mcp_down",
        MockOllamaAgentClient(),
        mcp_client_override=DownMCPClient(),
    )
    mcp_headers = {"Authorization": f"Bearer {issue_test_jwt(kp_mcp, merchant_id=MERCHANT_1_ID)}"}
    with TestClient(app_mcp_down, base_url="http://127.0.0.1:8000") as client:
        assert (
            client.post("/api/v1/chat", json={"message": "What is my balance?"}, headers=mcp_headers).status_code
            == 503
        )


def test_create_app_default_lifespan_wires_chat_and_mcp_client(tmp_path: Path) -> None:
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)

    keypair = generate_rsa_keypair()
    pub_pem = write_public_pem(tmp_path / "public.pem", keypair)
    settings = Settings(
        mock_data_dir=tools_dir,
        mcp_transport="in_memory",
        jwt_public_key_path=pub_pem,
    )
    deps = MCPDependencies(
        settings=settings,
        query_service=StubQueryService(),
        payment_client=MockPaymentClient(tools_dir / "mock_payments.json"),
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=RequestScopedAuthContextProvider(),
    )

    class StubQueryServiceWithLLM(StubQueryService):
        def __init__(self) -> None:
            super().__init__()
            self.llm_client = MockOllamaAgentClient(
                decisions=[
                    AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                    AgentDecision(action="final_response", response="Your balance is 2128.00 INR."),
                ]
            )

    app = create_app(
        settings=settings,
        warmup=False,
        query_service=StubQueryServiceWithLLM(),
        mcp_dependencies=deps,
    )
    headers = {"Authorization": f"Bearer {issue_test_jwt(keypair, merchant_id=MERCHANT_1_ID)}"}
    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        assert client.get("/health").status_code == 200
        resp = client.post("/api/v1/chat", json={"message": "Check my balance"}, headers=headers)
        assert resp.status_code == 200
        assert "2128.00" in resp.json()["message"]
