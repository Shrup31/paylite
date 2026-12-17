"""Tests verifying clearly separated Mock (DevAuthContextProvider) and REST/JWT auth modes."""

from pathlib import Path
import shutil
import time
from uuid import UUID

from fastapi.testclient import TestClient
import httpx
import pytest

from app.agent.agent import PayLiteAgent
from app.agent.conversation_manager import InMemoryConversationManager
from app.agent.tool_selector import AgentDecision
from app.auth.auth_context import (
    DEV_TEST_MERCHANT_ID,
    DEV_TEST_PERMISSIONS,
    DEV_TEST_ROLE,
    DEV_TEST_USER_ID,
    DevAuthContextProvider,
    RequestScopedAuthContextProvider,
    get_request_auth_context,
)
from app.clients.ledger_client import MockLedgerClient, RestLedgerClient
from app.clients.payment_client import MockPaymentClient, RestPaymentClient
from app.config.settings import Settings
from app.main import create_app
from app.mcp.client import PayLiteMCPClient
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.services.chat_service import ChatService
from tests.auth_helpers import generate_rsa_keypair, issue_test_jwt, write_public_pem
from tests.mcp_helpers import MERCHANT_2_ID, StubQueryService

ROOT_TOOLS = Path(__file__).resolve().parents[2] / "tools"
P1_CAPTURED = "a1000000-0000-4000-8000-000000000001"
P2_CAPTURED = "b2000000-0000-4000-8000-000000000001"
OTHER_JWT_MERCHANT_ID = UUID("2736fd59-3e24-4fe9-af05-9390b05e7d87")


class SequenceLLM:
    def __init__(self, decisions: list[AgentDecision]) -> None:
        self._decisions = list(decisions)
        self._idx = 0

    def chat_structured(self, messages, schema_model, **kwargs):
        d = self._decisions[min(self._idx, len(self._decisions) - 1)]
        self._idx += 1
        return d

    def close(self) -> None:
        pass


def _copy_tools(tmp_path: Path) -> Path:
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)
    return tools_dir


def test_mock_mode_uses_dev_auth_provider_and_ignores_jwt_merchant_id(tmp_path: Path) -> None:
    tools_dir = _copy_tools(tmp_path)
    keypair = generate_rsa_keypair()
    pub_pem = write_public_pem(tmp_path / "public.pem", keypair)

    settings = Settings(
        app_env="development",
        payment_backend="mock",
        ledger_backend="mock",
        invoice_backend="mock",
        use_mock_backend=True,
        mock_data_dir=tools_dir,
        jwt_public_key_path=pub_pem,
    )
    assert settings.is_dev_mock_auth_enabled is True

    class StubQueryWithLLM(StubQueryService):
        def __init__(self) -> None:
            super().__init__()
            self.llm_client = SequenceLLM(
                [
                    AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                    AgentDecision(action="final_response", response="Your INR balance is 2128.00."),
                    AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                    AgentDecision(action="final_response", response="Your INR balance is 2128.00."),
                    AgentDecision(
                        action="tool_call",
                        tool_name="get_payment_status",
                        arguments={"payment_id": P1_CAPTURED},
                    ),
                    AgentDecision(action="final_response", response="Payment is CAPTURED."),
                    AgentDecision(
                        action="tool_call",
                        tool_name="list_recent_payments",
                        arguments={"limit": 5},
                    ),
                    AgentDecision(action="final_response", response="Listed recent payments."),
                    AgentDecision(
                        action="tool_call",
                        tool_name="create_refund",
                        arguments={"payment_id": P1_CAPTURED, "amount": "200.00"},
                    ),
                    AgentDecision(action="final_response", response="Please confirm refund of 200.00 INR."),
                    AgentDecision(
                        action="tool_call",
                        tool_name="create_refund",
                        arguments={"payment_id": P1_CAPTURED},
                    ),
                    AgentDecision(
                        action="tool_call",
                        tool_name="get_payment_status",
                        arguments={"payment_id": P2_CAPTURED},
                    ),
                ]
            )

    app = create_app(
        settings=settings,
        warmup=False,
        query_service=StubQueryWithLLM(),
    )
    assert app.state.auth_mode == "mock_dev"
    assert isinstance(app.state.dev_auth_provider, DevAuthContextProvider)
    dev_ctx = app.state.dev_auth_provider.get_current_auth_context()
    assert dev_ctx.user_id == DEV_TEST_USER_ID
    assert dev_ctx.merchant_id == DEV_TEST_MERCHANT_ID
    assert dev_ctx.require_merchant_id() == DEV_TEST_MERCHANT_ID
    assert dev_ctx.role == DEV_TEST_ROLE
    assert dev_ctx.permissions == DEV_TEST_PERMISSIONS

    # Even when a JWT with a completely different merchantId (2736fd59-...) is supplied,
    # or when no JWT is supplied at all, mock mode must use DEV_TEST_MERCHANT_ID.
    other_jwt = issue_test_jwt(
        keypair,
        merchant_id=OTHER_JWT_MERCHANT_ID,
        role="MERCHANT_ADMIN",
        permissions=list(DEV_TEST_PERMISSIONS),
    )

    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        # 1. get_balance without JWT succeeds and finds Merchant 1 INR account (2128.00)
        r_bal_no_jwt = client.post("/api/v1/chat", json={"message": "What is my current balance?"})
        assert r_bal_no_jwt.status_code == 200
        assert r_bal_no_jwt.json()["tool_calls"] == [{"tool_name": "get_balance", "status": "success"}]
        assert "2128.00" in r_bal_no_jwt.json()["message"]

        # 2. get_balance WITH a JWT carrying merchant 2736fd59-... still uses DEV_TEST_MERCHANT_ID
        r_bal_with_jwt = client.post(
            "/api/v1/chat",
            json={"message": "What is my current balance?"},
            headers={"Authorization": f"Bearer {other_jwt}"},
        )
        assert r_bal_with_jwt.status_code == 200
        assert r_bal_with_jwt.json()["tool_calls"] == [{"tool_name": "get_balance", "status": "success"}]
        assert "2128.00" in r_bal_with_jwt.json()["message"]

        # 3. get_payment_status uses DEV_TEST_MERCHANT_ID
        r_pay = client.post("/api/v1/chat", json={"message": f"Check {P1_CAPTURED}"})
        assert r_pay.status_code == 200
        assert r_pay.json()["tool_calls"] == [{"tool_name": "get_payment_status", "status": "success"}]

        # 4. list_recent_payments uses DEV_TEST_MERCHANT_ID
        r_list = client.post("/api/v1/chat", json={"message": "Show recent payments"})
        assert r_list.status_code == 200
        assert r_list.json()["tool_calls"] == [{"tool_name": "list_recent_payments", "status": "success"}]

        # 4. create_refund two-step confirmation uses DEV_TEST_MERCHANT_ID
        r_ref1 = client.post("/api/v1/chat", json={"message": f"Refund 200 on {P1_CAPTURED}"})
        assert r_ref1.status_code == 200
        assert r_ref1.json()["pending_refund"]["amount"] == "200.00"
        conv_id = r_ref1.json()["conversation_id"]

        r_ref2 = client.post(
            "/api/v1/chat",
            json={"message": "Yes, confirm", "conversation_id": conv_id},
        )
        assert r_ref2.status_code == 200
        assert r_ref2.json()["tool_calls"] == [{"tool_name": "create_refund", "status": "success"}]

        # 5. Merchant 2 payment still cannot be accessed in mock mode (merchant isolation preserved)
        r_m2_denied = client.post("/api/v1/chat", json={"message": f"Check {P2_CAPTURED}"})
        assert r_m2_denied.status_code == 403

    # Request scope must always be reset after HTTP calls complete.
    assert get_request_auth_context() is None


def test_mixed_and_rest_modes_enforce_jwt_and_never_use_dev_auth(tmp_path: Path) -> None:
    keypair = generate_rsa_keypair()
    wrong_keypair = generate_rsa_keypair()
    pub_pem = write_public_pem(tmp_path / "public.pem", keypair)

    # Mixed mode (PAYMENT_BACKEND=rest, LEDGER_BACKEND=mock) even with USE_MOCK_BACKEND=true
    # MUST keep JWT authentication active and never use DevAuthContextProvider.
    mixed_settings = Settings(
        app_env="development",
        payment_backend="rest",
        ledger_backend="mock",
        invoice_backend="mock",
        use_mock_backend=True,
        mock_data_dir=_copy_tools(tmp_path),
        jwt_public_key_path=pub_pem,
    )
    assert mixed_settings.is_dev_mock_auth_enabled is False

    mixed_app = create_app(
        settings=mixed_settings,
        warmup=False,
        query_service=StubQueryService(),
    )
    assert mixed_app.state.auth_mode == "jwt"
    assert mixed_app.state.dev_auth_provider is None

    now = int(time.time())
    expired_tok = issue_test_jwt(keypair, iat=now - 600, exp=now - 10)
    wrong_sig_tok = issue_test_jwt(wrong_keypair, iat=now - 10, exp=now + 300)
    wrong_iss_tok = issue_test_jwt(keypair, issuer="bad-issuer", iat=now - 10, exp=now + 300)
    wrong_aud_tok = issue_test_jwt(keypair, audience=["bad-aud"], iat=now - 10, exp=now + 300)

    with TestClient(mixed_app, base_url="http://127.0.0.1:8000") as client:
        assert client.post("/api/v1/chat", json={"message": "What is my balance?"}).status_code == 401
        for bad_tok in (expired_tok, wrong_sig_tok, wrong_iss_tok, wrong_aud_tok):
            assert (
                client.post(
                    "/api/v1/chat",
                    json={"message": "What is my balance?"},
                    headers={"Authorization": f"Bearer {bad_tok}"},
                ).status_code
                == 401
            )


def test_production_rejects_dev_mock_auth_configuration(tmp_path: Path) -> None:
    pub_pem = write_public_pem(tmp_path / "public.pem", generate_rsa_keypair())
    with pytest.raises(ValueError, match="APP_ENV=production"):
        Settings(
            app_env="production",
            use_mock_backend=True,
            jwt_public_key_path=pub_pem,
        )

    prod_settings = Settings(
        app_env="production",
        payment_backend="rest",
        ledger_backend="rest",
        invoice_backend="rest",
        use_mock_backend=False,
        jwt_public_key_path=pub_pem,
    )
    assert prod_settings.is_dev_mock_auth_enabled is False
    prod_app = create_app(settings=prod_settings, warmup=False, query_service=StubQueryService())
    assert prod_app.state.auth_mode == "jwt"
    assert prod_app.state.dev_auth_provider is None
    with TestClient(prod_app, base_url="http://127.0.0.1:8000") as client:
        assert client.post("/api/v1/chat", json={"message": "Balance?"}).status_code == 401


def test_rest_mode_get_balance_uses_jwt_merchant_and_forwards_token(tmp_path: Path) -> None:
    keypair = generate_rsa_keypair()
    pub_pem = write_public_pem(tmp_path / "public.pem", keypair)
    rest_settings = Settings(
        app_env="development",
        payment_backend="rest",
        ledger_backend="rest",
        invoice_backend="rest",
        use_mock_backend=False,
        jwt_public_key_path=pub_pem,
    )
    acc_id = UUID("d2000000-0000-4000-8000-000000000001")
    forwarded_auths: list[str] = []

    def ledger_handler(request: httpx.Request) -> httpx.Response:
        forwarded_auths.append(request.headers.get("authorization", ""))
        if request.url.path == "/api/v1/ledger/accounts":
            return httpx.Response(
                200,
                json={
                    "content": [
                        {
                            "id": str(acc_id),
                            "merchantId": str(MERCHANT_2_ID),
                            "accountName": "Merchant 2 INR",
                            "accountType": "MERCHANT_PAYABLE",
                            "normalBalance": "CREDIT",
                            "currency": "INR",
                            "status": "ACTIVE",
                            "createdAt": "2026-12-01T00:00:00Z",
                        }
                    ],
                    "page": 0,
                    "size": 100,
                    "totalElements": 1,
                    "totalPages": 1,
                },
            )
        if request.url.path == f"/api/v1/ledger/accounts/{acc_id}/balance":
            return httpx.Response(
                200,
                json={
                    "accountId": str(acc_id),
                    "currency": "INR",
                    "normalBalance": "CREDIT",
                    "balance": 4137.00,
                    "asOf": "2026-12-17T07:15:00Z",
                },
            )
        return httpx.Response(404, json={"code": "NOT_FOUND", "detail": "Not found"})

    with httpx.Client(transport=httpx.MockTransport(ledger_handler)) as l_http:
        auth_provider = RequestScopedAuthContextProvider()
        deps = MCPDependencies(
            settings=rest_settings,
            query_service=StubQueryService(),
            payment_client=RestPaymentClient(rest_settings.resolved_payment_service_base_url),
            ledger_client=RestLedgerClient(rest_settings.resolved_ledger_service_base_url, http_client=l_http),
            auth_provider=auth_provider,
        )
        server = create_mcp_server(deps=deps)
        mcp_client = PayLiteMCPClient(transport="in_memory", server=server)
        conv_manager = InMemoryConversationManager(history_limit=20)
        llm = SequenceLLM(
            [
                AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                AgentDecision(action="final_response", response="Your INR balance is 4137.00."),
            ]
        )
        agent = PayLiteAgent(llm_client=llm, mcp_client=mcp_client, conversation_manager=conv_manager)
        chat_service = ChatService(agent=agent, conversation_manager=conv_manager, auth_provider=auth_provider)
        app = create_app(
            settings=rest_settings,
            warmup=False,
            query_service=StubQueryService(),
            mcp_dependencies=deps,
            chat_service=chat_service,
        )

        m2_tok = issue_test_jwt(
            keypair,
            merchant_id=MERCHANT_2_ID,
            role="MERCHANT_ADMIN",
            permissions=["ASSISTANT_USE", "LEDGER_READ"],
        )
        with TestClient(app, base_url="http://127.0.0.1:8000") as client:
            r = client.post(
                "/api/v1/chat",
                json={"message": "What is my current balance?"},
                headers={"Authorization": f"Bearer {m2_tok}"},
            )
            assert r.status_code == 200
            assert "4137.00" in r.json()["message"]

    assert forwarded_auths == [f"Bearer {m2_tok}", f"Bearer {m2_tok}"]
