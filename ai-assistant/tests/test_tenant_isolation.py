"""Tenant isolation tests across Merchants A & B and null-scope Platform Admin via HTTP JWTs."""

from pathlib import Path
import shutil
from uuid import UUID

from fastapi.testclient import TestClient

from app.agent.agent import PayLiteAgent
from app.agent.conversation_manager import InMemoryConversationManager
from app.agent.tool_selector import AgentDecision
from app.auth.auth_context import DEV_TEST_PERMISSIONS, RequestScopedAuthContextProvider
from app.auth.jwt_handler import JWTVerifier
from app.clients.ledger_client import MockLedgerClient
from app.clients.payment_client import MockPaymentClient
from app.config.settings import Settings
from app.main import create_app
from app.mcp.client import PayLiteMCPClient
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.services.chat_service import ChatService
from tests.auth_helpers import generate_rsa_keypair, issue_test_jwt, write_public_pem
from tests.mcp_helpers import MERCHANT_1_ID, MERCHANT_2_ID, StubQueryService

ROOT_TOOLS = Path(__file__).resolve().parents[2] / "tools"
MERCHANT_B_PAYMENT = "b2000000-0000-4000-8000-000000000001"


class DynamicScriptedLLM:
    def __init__(self) -> None:
        self.decisions: list[AgentDecision] = []
        self._idx = 0

    def set_plan(self, decisions: list[AgentDecision]) -> None:
        self.decisions = list(decisions)
        self._idx = 0

    def chat_structured(self, messages, schema_model, **kwargs):
        d = self.decisions[min(self._idx, len(self.decisions) - 1)]
        self._idx += 1
        return d

    def close(self) -> None:
        pass


def _setup_isolation_env(tmp_path: Path):
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)

    keypair = generate_rsa_keypair()
    pub_pem = write_public_pem(tmp_path / "public.pem", keypair)
    settings = Settings(
        mock_data_dir=tools_dir,
        jwt_public_key_path=pub_pem,
        use_mock_backend=False,
    )
    verifier = JWTVerifier.from_settings(settings)

    llm = DynamicScriptedLLM()
    auth_provider = RequestScopedAuthContextProvider()
    payment_client = MockPaymentClient(tools_dir / "mock_payments.json")
    deps = MCPDependencies(
        settings=settings,
        query_service=StubQueryService(),
        payment_client=payment_client,
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=auth_provider,
    )
    server = create_mcp_server(deps=deps)
    mcp_client = PayLiteMCPClient(transport="in_memory", server=server)
    conv_manager = InMemoryConversationManager(history_limit=20)
    agent = PayLiteAgent(
        llm_client=llm,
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
    return app, keypair, llm, payment_client


def test_merchant_isolation_and_spoofed_llm_identity_rejection(tmp_path: Path) -> None:
    app, keypair, llm, payment_client = _setup_isolation_env(tmp_path)

    token_a = issue_test_jwt(
        keypair,
        user_id=UUID("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"),
        merchant_id=MERCHANT_1_ID,
        role="MERCHANT_ADMIN",
        permissions=list(DEV_TEST_PERMISSIONS),
    )
    token_b = issue_test_jwt(
        keypair,
        user_id=UUID("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1"),
        merchant_id=MERCHANT_2_ID,
        role="MERCHANT_ADMIN",
        permissions=list(DEV_TEST_PERMISSIONS),
    )
    token_platform = issue_test_jwt(
        keypair,
        user_id=UUID("cccccccc-cccc-4ccc-8ccc-ccccccccccc1"),
        merchant_id=None,
        role="PLATFORM_ADMIN",
        permissions=["MERCHANT_READ", "LEDGER_READ"],
    )

    h_a = {"Authorization": f"Bearer {token_a}"}
    h_b = {"Authorization": f"Bearer {token_b}"}
    h_plat = {"Authorization": f"Bearer {token_platform}"}

    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        llm.set_plan(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="get_balance",
                    arguments={"currency": "INR", "merchant_id": str(MERCHANT_2_ID)},
                ),
                AgentDecision(action="final_response", response="Balance is 2128.00 INR."),
            ]
        )
        res_a_bal = client.post("/api/v1/chat", json={"message": "Balance?"}, headers=h_a)
        assert res_a_bal.status_code == 200
        assert "2128.00" in res_a_bal.json()["message"]
        conv_a_id = res_a_bal.json()["conversation_id"]

        llm.set_plan(
            [
                AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                AgentDecision(action="final_response", response="Merchant B INR balance is 4137.00."),
            ]
        )
        res_b_bal = client.post("/api/v1/chat", json={"message": "Balance?"}, headers=h_b)
        assert res_b_bal.status_code == 200
        assert "4137.00" in res_b_bal.json()["message"]

        llm.set_plan(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="get_payment_status",
                    arguments={"payment_id": MERCHANT_B_PAYMENT},
                )
            ]
        )
        assert (
            client.post(
                "/api/v1/chat",
                json={"message": f"Check {MERCHANT_B_PAYMENT}"},
                headers=h_a,
            ).status_code
            == 403
        )

        llm.set_plan(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="list_recent_payments",
                    arguments={"limit": 10, "merchant_id": str(MERCHANT_2_ID)},
                ),
                AgentDecision(action="final_response", response="Listed only Merchant A payments."),
            ]
        )
        res_a_list = client.post("/api/v1/chat", json={"message": "List payments"}, headers=h_a)
        assert res_a_list.status_code == 200
        assert MERCHANT_B_PAYMENT not in res_a_list.text

        llm.set_plan(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": MERCHANT_B_PAYMENT, "amount": "50.00"},
                )
            ]
        )
        assert (
            client.post(
                "/api/v1/chat",
                json={"message": f"Refund 50 on {MERCHANT_B_PAYMENT}"},
                headers=h_a,
            ).status_code
            == 403
        )
        assert payment_client.get_payment_status(MERCHANT_B_PAYMENT, MERCHANT_2_ID).status.value == "CAPTURED"

        llm.set_plan(
            [AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"})]
        )
        assert client.post("/api/v1/chat", json={"message": "Balance?"}, headers=h_plat).status_code == 403
        assert client.get(f"/api/v1/chat/history/{conv_a_id}", headers=h_plat).status_code == 403
