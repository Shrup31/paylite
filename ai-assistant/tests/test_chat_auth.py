"""Integration tests for JWT-protected FastAPI Chat API, correlation IDs, and downstream propagation."""

import asyncio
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
from app.auth.auth_context import RequestScopedAuthContextProvider
from app.auth.jwt_handler import JWTVerifier
from app.clients.exceptions import (
    DownstreamBadResponseError,
    DownstreamServiceUnavailableError,
    DownstreamTimeoutError,
    PayLiteClientError,
)
from app.clients.invoice_client import RestInvoiceClient
from app.clients.ledger_client import MockLedgerClient, RestLedgerClient
from app.clients.payment_client import MockPaymentClient, RestPaymentClient
from app.config.settings import Settings
from app.main import create_app
from app.mcp.client import PayLiteMCPClient
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.rag.schemas.query import (
    Citation,
    QueryStatus,
    RAGQueryResponse,
    RetrievalSummary,
)
from app.services.chat_service import ChatService
from tests.auth_helpers import generate_rsa_keypair, issue_test_jwt, write_public_pem
from tests.mcp_helpers import MERCHANT_1_ID, StubQueryService

ROOT_TOOLS = Path(__file__).resolve().parents[2] / "tools"
P1_CAPTURED = "a1000000-0000-4000-8000-000000000001"


class ScriptedChatLLM:
    def __init__(self, decisions: list[AgentDecision]) -> None:
        self._decisions = list(decisions)
        self._idx = 0

    def chat_structured(self, messages, schema_model, **kwargs):
        d = self._decisions[min(self._idx, len(self._decisions) - 1)]
        self._idx += 1
        return d

    def close(self) -> None:
        pass


def _build_secure_chat_app(tmp_path: Path, llm_client):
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

    rag_stub = StubQueryService(
        response=RAGQueryResponse(
            question="What is PayLite's refund policy?",
            answer="Refunds are processed within 5 to 7 business days after approval.",
            citations=[
                Citation(
                    source="PayLite_Refund_Policy.md",
                    page_number=None,
                    chunk_id="c0b59e8ec8802434_c0005",
                    source_reference=1,
                )
            ],
            retrieval=RetrievalSummary(retrieved_chunks=4, reranked_chunks=2),
            status=QueryStatus.SUCCESS,
        )
    )
    auth_provider = RequestScopedAuthContextProvider()
    deps = MCPDependencies(
        settings=settings,
        query_service=rag_stub,
        payment_client=MockPaymentClient(tools_dir / "mock_payments.json"),
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=auth_provider,
    )
    server = create_mcp_server(deps=deps)
    mcp_client = PayLiteMCPClient(transport="in_memory", server=server)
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
        query_service=rag_stub,
        mcp_dependencies=deps,
        chat_service=chat_service,
        jwt_verifier=verifier,
    )
    return app, keypair, deps


def test_chat_requires_valid_jwt_and_never_exposes_claims(tmp_path: Path) -> None:
    app, keypair, _ = _build_secure_chat_app(
        tmp_path,
        ScriptedChatLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="search_policies",
                    arguments={"query": "What is PayLite's refund policy?"},
                ),
                AgentDecision(
                    action="final_response",
                    response="Refunds take 5 to 7 business days per PayLite_Refund_Policy.md.",
                ),
            ]
        ),
    )

    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        r_no_auth = client.post("/api/v1/chat", json={"message": "What is PayLite's refund policy?"})
        assert r_no_auth.status_code == 401
        assert r_no_auth.headers.get("www-authenticate") == "Bearer"
        assert "X-Correlation-Id" in r_no_auth.headers

        r_bad_auth = client.post(
            "/api/v1/chat",
            json={"message": "What is PayLite's refund policy?"},
            headers={"Authorization": "Bearer invalid.jwt.token"},
        )
        assert r_bad_auth.status_code == 401

        token = issue_test_jwt(keypair, merchant_id=MERCHANT_1_ID, role="MERCHANT_STAFF", permissions=[])
        r_ok = client.post(
            "/api/v1/chat",
            json={"message": "What is PayLite's refund policy?"},
            headers={"Authorization": f"Bearer {token}"},
        )
        assert r_ok.status_code == 200
        body = r_ok.json()
        assert body["success"] is True
        assert body["tool_calls"] == [{"tool_name": "search_policies", "status": "success"}]
        assert len(body["citations"]) == 1
        assert token not in r_ok.text


def test_chat_authorized_and_unauthorized_mcp_operations(tmp_path: Path) -> None:
    app, keypair, _ = _build_secure_chat_app(
        tmp_path,
        ScriptedChatLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="get_payment_status",
                    arguments={"payment_id": P1_CAPTURED},
                ),
                AgentDecision(action="final_response", response=f"Payment {P1_CAPTURED} is CAPTURED."),
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": P1_CAPTURED, "amount": "100.00"},
                ),
                AgentDecision(
                    action="tool_call",
                    tool_name="get_balance",
                    arguments={"currency": "INR"},
                ),
            ]
        ),
    )

    now = int(time.time())
    staff_token = issue_test_jwt(
        keypair,
        merchant_id=MERCHANT_1_ID,
        role="MERCHANT_STAFF",
        permissions=["PAYMENT_CREATE", "PAYMENT_READ", "ASSISTANT_USE"],
        iat=now - 5,
        exp=now + 300,
    )
    staff_headers = {"Authorization": f"Bearer {staff_token}"}

    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        r_read = client.post(
            "/api/v1/chat",
            json={"message": f"Check status of {P1_CAPTURED}"},
            headers=staff_headers,
        )
        assert r_read.status_code == 200
        assert r_read.json()["tool_calls"] == [
            {"tool_name": "get_payment_status", "status": "success"}
        ]

        assert (
            client.post(
                "/api/v1/chat",
                json={"message": f"Refund 100 INR on {P1_CAPTURED}"},
                headers=staff_headers,
            ).status_code
            == 403
        )

        assert (
            client.post(
                "/api/v1/chat",
                json={"message": "What is my balance?"},
                headers=staff_headers,
            ).status_code
            == 403
        )


def test_request_scoped_jwt_and_correlation_propagation(tmp_path: Path) -> None:
    observed: dict[str, str] = {}

    app, keypair, deps = _build_secure_chat_app(
        tmp_path,
        ScriptedChatLLM(
            [
                AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                AgentDecision(action="final_response", response="Balance fetched."),
            ]
        ),
    )

    real_ledger = deps.ledger_client

    class TokenCapturingLedgerClient:
        def get_balance(self, merchant_id, currency="INR", *, correlation_id=None):
            l_headers = RestLedgerClient("http://localhost:8083")._build_headers(
                merchant_id,
                correlation_id=correlation_id,
            )
            p_headers = RestPaymentClient("http://localhost:8082")._build_headers(
                merchant_id,
                correlation_id=correlation_id,
                idempotency_key="idem-1",
            )
            observed["ledger_auth"] = l_headers["Authorization"]
            observed["payment_auth"] = p_headers["Authorization"]
            observed["ledger_corr"] = l_headers["X-Correlation-Id"]
            observed["payment_corr"] = p_headers["X-Correlation-Id"]
            observed["invoice_auth"] = RestInvoiceClient("http://localhost:8084")._build_headers(
                merchant_id,
                correlation_id=correlation_id,
            )["Authorization"]
            return real_ledger.get_balance(merchant_id, currency=currency, correlation_id=correlation_id)

    deps.ledger_client = TokenCapturingLedgerClient()
    token = issue_test_jwt(keypair, merchant_id=MERCHANT_1_ID, role="MERCHANT_ADMIN")

    with TestClient(app, base_url="http://127.0.0.1:8000") as client:
        res = client.post(
            "/api/v1/chat",
            json={"message": "What is my balance?"},
            headers={"Authorization": f"Bearer {token}", "X-Correlation-Id": "req-corr-999"},
        )
        assert res.status_code == 200
        assert res.headers.get("X-Correlation-Id") == "req-corr-999"
        assert observed == {
            "ledger_auth": f"Bearer {token}",
            "payment_auth": f"Bearer {token}",
            "ledger_corr": "req-corr-999",
            "payment_corr": "req-corr-999",
            "invoice_auth": f"Bearer {token}",
        }

    with pytest.raises(PayLiteClientError):
        RestPaymentClient("http://localhost:8082")._build_headers(MERCHANT_1_ID)


def test_chat_maps_downstream_timeout_unavailable_and_bad_response(tmp_path: Path) -> None:
    for idx, (exc, expected_status) in enumerate(
        [
            (DownstreamTimeoutError(), 504),
            (DownstreamServiceUnavailableError(), 503),
            (DownstreamBadResponseError(), 502),
        ]
    ):
        app, keypair, deps = _build_secure_chat_app(
            tmp_path / f"ds_{idx}",
            ScriptedChatLLM(
                [AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"})]
            ),
        )

        class FailingLedger:
            def __init__(self, err):
                self._err = err

            def get_balance(self, *args, **kwargs):
                raise self._err

        deps.ledger_client = FailingLedger(exc)
        tok = issue_test_jwt(keypair, merchant_id=MERCHANT_1_ID, role="MERCHANT_ADMIN")
        with TestClient(app, base_url="http://127.0.0.1:8000") as client:
            resp = client.post(
                "/api/v1/chat",
                json={"message": "Balance?"},
                headers={"Authorization": f"Bearer {tok}"},
            )
            assert resp.status_code == expected_status
            assert "X-Correlation-Id" in resp.headers


@pytest.mark.asyncio
async def test_concurrent_users_isolate_jwts_and_never_expose_token_to_llm(tmp_path: Path) -> None:
    from app.schemas.chat import ChatRequest
    from tests.mcp_helpers import MERCHANT_2_ID

    captured_prompts: list[str] = []
    observed_downstream_auth: list[tuple[str, str]] = []

    class PromptCapturingLLM:
        def chat_structured(self, messages, schema_model, **kwargs):
            for msg in messages:
                captured_prompts.append(str(msg.get("content", "")))
            if any(
                m.get("role") == "tool"
                or "Invoked get_balance" in str(m.get("content", ""))
                or "available_balance" in str(m.get("content", ""))
                for m in messages
            ):
                return AgentDecision(action="final_response", response="Balance retrieved.")
            return AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"})

        def close(self) -> None:
            pass

    app, keypair, deps = _build_secure_chat_app(tmp_path, PromptCapturingLLM())
    real_ledger = deps.ledger_client

    class ConcurrentLedgerSpy:
        def get_balance(self, merchant_id, currency="INR", *, correlation_id=None):
            headers = RestLedgerClient("http://localhost:8083")._build_headers(
                merchant_id,
                correlation_id=correlation_id,
            )
            observed_downstream_auth.append((str(merchant_id.merchant_id), headers["Authorization"]))
            return real_ledger.get_balance(merchant_id, currency=currency, correlation_id=correlation_id)

    deps.ledger_client = ConcurrentLedgerSpy()

    tok_a = issue_test_jwt(
        keypair,
        user_id=UUID("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"),
        merchant_id=MERCHANT_1_ID,
        role="MERCHANT_ADMIN",
    )
    tok_b = issue_test_jwt(
        keypair,
        user_id=UUID("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1"),
        merchant_id=MERCHANT_2_ID,
        role="MERCHANT_ADMIN",
    )

    transport = httpx.ASGITransport(app=app)
    async with app.router.lifespan_context(app):
        async with httpx.AsyncClient(transport=transport, base_url="http://127.0.0.1:8000") as ac:
            res_a, res_b = await asyncio.gather(
                ac.post(
                    "/api/v1/chat",
                    json={"message": "What is my balance?"},
                    headers={"Authorization": f"Bearer {tok_a}"},
                ),
                ac.post(
                    "/api/v1/chat",
                    json={"message": "What is my balance?"},
                    headers={"Authorization": f"Bearer {tok_b}"},
                ),
            )

    assert res_a.status_code == 200
    assert res_b.status_code == 200
    assert (str(MERCHANT_1_ID), f"Bearer {tok_a}") in observed_downstream_auth
    assert (str(MERCHANT_2_ID), f"Bearer {tok_b}") in observed_downstream_auth
    assert not any((str(MERCHANT_1_ID), f"Bearer {tok_b}") == item for item in observed_downstream_auth)
    assert not any((str(MERCHANT_2_ID), f"Bearer {tok_a}") == item for item in observed_downstream_auth)
    joined_prompts = "\n".join(captured_prompts)
    assert tok_a not in joined_prompts
    assert tok_b not in joined_prompts
    assert tok_a not in res_a.text
    assert tok_b not in res_b.text
