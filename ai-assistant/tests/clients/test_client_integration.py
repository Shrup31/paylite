"""Cross-module integration tests for mock datasets, factory selection, and path resolution."""

import json
import logging
from pathlib import Path
from uuid import UUID

from fastapi.testclient import TestClient
import httpx
from pydantic import ValidationError
import pytest

from app.agent.agent import PayLiteAgent
from app.agent.conversation_manager import InMemoryConversationManager
from app.agent.tool_selector import AgentDecision
from app.auth.auth_context import DEV_TEST_PERMISSIONS, RequestScopedAuthContextProvider
from app.auth.jwt_handler import JWTVerifier
from app.clients.base import MerchantContext
from app.clients.exceptions import DownstreamServiceUnavailableError, DownstreamTimeoutError
from app.clients.factory import get_invoice_client, get_ledger_client, get_payment_client
from app.clients.invoice_client import MockInvoiceClient, RestInvoiceClient
from app.clients.ledger_client import MockLedgerClient, RestLedgerClient
from app.clients.payment_client import MockPaymentClient, RestPaymentClient
from app.config.settings import Settings
from app.main import create_app
from app.mcp.client import PayLiteMCPClient
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.schemas.invoice import InvoiceStatus
from app.schemas.ledger import LedgerTransactionType
from app.schemas.payment import PaymentStatus
from app.services.chat_service import ChatService
from tests.auth_helpers import generate_rsa_keypair, issue_test_jwt, write_public_pem
from tests.mcp_helpers import MERCHANT_1_ID, MERCHANT_2_ID, StubQueryService

ROOT_TOOLS = Path(__file__).resolve().parents[3] / "tools"


def test_cross_dataset_consistency() -> None:
    payments_data = json.loads((ROOT_TOOLS / "mock_payments.json").read_text(encoding="utf-8"))
    ledger_data = json.loads((ROOT_TOOLS / "mock_ledger.json").read_text(encoding="utf-8"))
    invoices_data = json.loads((ROOT_TOOLS / "mock_invoices.json").read_text(encoding="utf-8"))

    payment_merchants = {p["merchant_id"] for p in payments_data["payments"]}
    ledger_merchants = {a["merchant_id"] for a in ledger_data["accounts"]}
    invoice_merchants = {i["merchant_id"] for i in invoices_data["invoices"]}

    assert len(payment_merchants) >= 3
    assert payment_merchants == ledger_merchants == invoice_merchants

    payments_by_id = {p["payment_id"]: p for p in payments_data["payments"]}

    # Verify CAPTURE and REFUND ledger transactions reference valid payments for the same merchant.
    for tx in ledger_data["transactions"]:
        if tx["transaction_type"] in {
            LedgerTransactionType.CAPTURE.value,
            LedgerTransactionType.REFUND.value,
        }:
            ref_payment = payments_by_id.get(tx["reference_id"])
            assert ref_payment is not None
            assert ref_payment["merchant_id"] == tx["merchant_id"]
            assert ref_payment["currency"] == tx["currency"]

    # Verify PAID invoices link to valid captured/refunded payments for the same merchant.
    for inv in invoices_data["invoices"]:
        if inv["status"] == InvoiceStatus.PAID.value:
            linked_payment = payments_by_id.get(inv["payment_id"])
            assert linked_payment is not None
            assert linked_payment["merchant_id"] == inv["merchant_id"]
            assert linked_payment["status"] in {
                PaymentStatus.CAPTURED.value,
                PaymentStatus.PARTIALLY_REFUNDED.value,
                PaymentStatus.REFUNDED.value,
            }


def test_backend_factory_selection() -> None:
    mock_settings = Settings(
        payment_backend="mock",
        ledger_backend="mock",
        invoice_backend="mock",
        mock_data_dir=Path("../tools"),
    )
    assert isinstance(get_payment_client(mock_settings), MockPaymentClient)
    assert isinstance(get_ledger_client(mock_settings), MockLedgerClient)
    assert isinstance(get_invoice_client(mock_settings), MockInvoiceClient)

    rest_settings = Settings(
        payment_backend="rest",
        ledger_backend="rest",
        invoice_backend="rest",
    )
    assert isinstance(get_payment_client(rest_settings), RestPaymentClient)
    assert isinstance(get_ledger_client(rest_settings), RestLedgerClient)
    assert isinstance(get_invoice_client(rest_settings), RestInvoiceClient)


def test_clients_work_regardless_of_current_working_directory(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.chdir(tmp_path)
    settings = Settings()

    payment_client = get_payment_client(settings)
    ledger_client = get_ledger_client(settings)
    invoice_client = get_invoice_client(settings)

    merchant_1 = UUID("11111111-1111-4111-8111-111111111111")
    payments = payment_client.list_recent_payments(merchant_1, limit=5, page=1)
    balance = ledger_client.get_balance(merchant_1, currency="INR")
    invoices = invoice_client.list_invoices(merchant_1, limit=5, page=1)

    assert payments.total_items >= 1
    assert balance.currency == "INR"
    assert invoices.total_items >= 1


def test_mixed_backend_configuration_and_timeout_resolution(caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.INFO)
    mixed = Settings(
        payment_backend="rest",
        ledger_backend="mock",
        invoice_backend="mock",
        payment_service_base_url="http://127.0.0.1:18082",
        service_connect_timeout=2.5,
        service_read_timeout=15.0,
        mock_data_dir=Path("../tools"),
    )
    pay_client = get_payment_client(mixed)
    led_client = get_ledger_client(mixed)
    inv_client = get_invoice_client(mixed)

    assert isinstance(pay_client, RestPaymentClient)
    assert pay_client.base_url == "http://127.0.0.1:18082"
    assert isinstance(pay_client.timeout, httpx.Timeout)
    assert pay_client.timeout.connect == 2.5
    assert pay_client.timeout.read == 15.0
    assert isinstance(led_client, MockLedgerClient)
    assert isinstance(inv_client, MockInvoiceClient)

    joined_logs = "\n".join(rec.getMessage() for rec in caplog.records)
    assert "backend=rest client=RestPaymentClient service=payments" in joined_logs
    assert "backend=mock client=MockLedgerClient service=ledger" in joined_logs


def test_invalid_backend_and_rest_url_fail_on_startup() -> None:
    with pytest.raises(ValidationError):
        Settings(payment_backend="invalid_mode")
    with pytest.raises(ValidationError):
        Settings(ledger_backend="sqlite")
    with pytest.raises(ValidationError):
        Settings(ledger_backend="rest", ledger_service_base_url="not-a-valid-url")

    bad_constructed = Settings.model_construct(
        payment_backend="bogus",
        ledger_backend="mock",
        invoice_backend="mock",
    )
    with pytest.raises(ValueError, match="PAYMENT_BACKEND"):
        get_payment_client(bad_constructed)
    with pytest.raises(ValueError, match="PAYMENT_BACKEND"):
        create_app(settings=bad_constructed, warmup=False, query_service=StubQueryService())


def test_rest_mode_no_mock_fallback_and_structured_logging(caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.INFO)
    ctx = MerchantContext(
        userId=UUID("99999999-9999-4999-8999-999999999901"),
        merchantId=MERCHANT_1_ID,
        role="MERCHANT_ADMIN",
        permissions=["LEDGER_READ", "PAYMENT_READ"],
        access_token="super-secret-jwt-do-not-log",
    )

    def down_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("Connection refused", request=request)

    with httpx.Client(transport=httpx.MockTransport(down_handler)) as down_http:
        rest_ledger = RestLedgerClient("http://localhost:8083", http_client=down_http)
        with pytest.raises(DownstreamServiceUnavailableError):
            rest_ledger.get_balance(ctx, "INR", correlation_id="corr-no-fallback-1")

    def timeout_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("Timed out", request=request)

    with httpx.Client(transport=httpx.MockTransport(timeout_handler)) as to_http:
        rest_payment = RestPaymentClient("http://localhost:8082", http_client=to_http)
        with pytest.raises(DownstreamTimeoutError):
            rest_payment.get_payment_status(
                "a1000000-0000-4000-8000-000000000001",
                ctx,
                correlation_id="corr-no-fallback-2",
            )

    logs_text = "\n".join(rec.getMessage() for rec in caplog.records)
    assert "super-secret-jwt-do-not-log" not in logs_text
    assert "corr-no-fallback-1" in logs_text
    assert "service=ledger" in logs_text
    assert "corr-no-fallback-2" in logs_text
    assert "service=payments" in logs_text


def test_chat_api_rest_mode_end_to_end_with_jwt_and_refund_confirmation(
    tmp_path: Path,
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.INFO)
    keypair = generate_rsa_keypair()
    pub_pem = write_public_pem(tmp_path / "public.pem", keypair)
    settings = Settings(
        payment_backend="rest",
        ledger_backend="rest",
        invoice_backend="mock",
        payment_service_base_url="http://payments.local:8082",
        ledger_service_base_url="http://ledger.local:8083",
        jwt_public_key_path=pub_pem,
    )
    verifier = JWTVerifier.from_settings(settings)

    payment_id = UUID("a1000000-0000-4000-8000-000000000001")
    account_id = UUID("d1000000-0000-4000-8000-000000000011")
    refund_id = UUID("e1000000-0000-4000-8000-000000000077")
    recorded_calls: list[tuple[str, str, str, str]] = []

    def ledger_handler(request: httpx.Request) -> httpx.Response:
        recorded_calls.append(
            ("ledger", request.method, request.url.path, request.headers.get("authorization", ""))
        )
        if request.url.path == "/api/v1/ledger/accounts":
            return httpx.Response(
                200,
                json={
                    "content": [
                        {
                            "id": str(account_id),
                            "merchantId": str(MERCHANT_1_ID),
                            "accountName": "Merchant 1 Payable INR",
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
        if request.url.path == f"/api/v1/ledger/accounts/{account_id}/balance":
            return httpx.Response(
                200,
                json={
                    "accountId": str(account_id),
                    "currency": "INR",
                    "normalBalance": "CREDIT",
                    "balance": 2128.00,
                    "asOf": "2026-12-17T06:50:00Z",
                },
            )
        return httpx.Response(404, json={"code": "ACCOUNT_NOT_FOUND", "detail": "Not found"})

    refund_post_keys: list[str] = []

    def payment_handler(request: httpx.Request) -> httpx.Response:
        recorded_calls.append(
            ("payments", request.method, request.url.path, request.headers.get("authorization", ""))
        )
        if request.url.path == f"/api/payments/{payment_id}":
            return httpx.Response(
                200,
                json={
                    "paymentId": str(payment_id),
                    "merchantReference": "ORD-REST-1",
                    "amount": 1500.00,
                    "currency": "INR",
                    "method": "CARD",
                    "status": "CAPTURED",
                    "fee": 22.50,
                    "createdAt": "2026-12-09T09:00:00Z",
                    "merchantId": str(MERCHANT_1_ID),
                    "failureReason": None,
                    "cardLastFour": "4242",
                    "updatedAt": "2026-12-09T09:01:15Z",
                },
            )
        if request.url.path == f"/api/payments/{payment_id}/refund":
            refund_post_keys.append(request.headers.get("idempotency-key", ""))
            return httpx.Response(
                200,
                json={
                    "refundId": str(refund_id),
                    "paymentId": str(payment_id),
                    "amount": 400.00,
                    "currency": "INR",
                    "fee": 0.00,
                    "netAmount": 400.00,
                    "totalRefundedAmount": 400.00,
                    "remainingRefundableAmount": 1100.00,
                    "paymentStatus": "PARTIALLY_REFUNDED",
                    "createdAt": "2026-12-17T06:51:00Z",
                },
            )
        return httpx.Response(404, json={"code": "PAYMENT_NOT_FOUND", "detail": "Not found"})

    class ScriptedRestLLM:
        def __init__(self) -> None:
            self._decisions = [
                AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                AgentDecision(action="final_response", response="Your INR balance is 2128.00."),
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": str(payment_id), "amount": "400.00"},
                ),
                AgentDecision(action="final_response", response="Please confirm refunding 400.00 INR."),
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": str(payment_id)},
                ),
            ]
            self._idx = 0

        def chat_structured(self, messages, schema_model, **kwargs):
            d = self._decisions[min(self._idx, len(self._decisions) - 1)]
            self._idx += 1
            return d

        def close(self) -> None:
            pass

    with (
        httpx.Client(transport=httpx.MockTransport(ledger_handler)) as l_http,
        httpx.Client(transport=httpx.MockTransport(payment_handler)) as p_http,
    ):
        auth_provider = RequestScopedAuthContextProvider()
        deps = MCPDependencies(
            settings=settings,
            query_service=StubQueryService(),
            payment_client=RestPaymentClient(
                settings.resolved_payment_service_base_url,
                http_client=p_http,
            ),
            ledger_client=RestLedgerClient(
                settings.resolved_ledger_service_base_url,
                http_client=l_http,
            ),
            auth_provider=auth_provider,
        )
        server = create_mcp_server(deps=deps)
        mcp_client = PayLiteMCPClient(transport="in_memory", server=server)
        conv_manager = InMemoryConversationManager(history_limit=20)
        agent = PayLiteAgent(
            llm_client=ScriptedRestLLM(),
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

        m1_token = issue_test_jwt(
            keypair,
            merchant_id=MERCHANT_1_ID,
            role="MERCHANT_ADMIN",
            permissions=list(DEV_TEST_PERMISSIONS),
        )
        m2_token = issue_test_jwt(
            keypair,
            merchant_id=MERCHANT_2_ID,
            role="MERCHANT_ADMIN",
            permissions=list(DEV_TEST_PERMISSIONS),
        )
        m1_headers = {"Authorization": f"Bearer {m1_token}", "X-Correlation-Id": "corr-rest-e2e"}
        m2_headers = {"Authorization": f"Bearer {m2_token}"}

        with TestClient(app, base_url="http://127.0.0.1:8000") as client:
            r1 = client.post("/api/v1/chat", json={"message": "What is my balance?"}, headers=m1_headers)
            assert r1.status_code == 200
            conv_id = r1.json()["conversation_id"]

            r2 = client.post(
                "/api/v1/chat",
                json={"message": f"Refund 400 INR on {payment_id}", "conversation_id": conv_id},
                headers=m1_headers,
            )
            assert r2.status_code == 200
            assert r2.json()["pending_refund"]["amount"] == "400.00"
            assert len(refund_post_keys) == 0  # Not executed before confirmation

            # Cross-merchant confirmation must be blocked with 403
            r_cross = client.post(
                "/api/v1/chat",
                json={"message": "Yes, confirm", "conversation_id": conv_id},
                headers=m2_headers,
            )
            assert r_cross.status_code == 403
            assert len(refund_post_keys) == 0

            r3 = client.post(
                "/api/v1/chat",
                json={"message": "Yes, confirm the refund", "conversation_id": conv_id},
                headers=m1_headers,
            )
            assert r3.status_code == 200
            assert r3.json()["tool_calls"] == [{"tool_name": "create_refund", "status": "success"}]
            assert len(refund_post_keys) == 1
            assert refund_post_keys[0]  # Non-empty Idempotency-Key

    assert ("ledger", "GET", "/api/v1/ledger/accounts", f"Bearer {m1_token}") in recorded_calls
    assert ("ledger", "GET", f"/api/v1/ledger/accounts/{account_id}/balance", f"Bearer {m1_token}") in recorded_calls
    assert ("payments", "GET", f"/api/payments/{payment_id}", f"Bearer {m1_token}") in recorded_calls
    assert ("payments", "POST", f"/api/payments/{payment_id}/refund", f"Bearer {m1_token}") in recorded_calls

    logs_text = "\n".join(rec.getMessage() for rec in caplog.records)
    assert m1_token not in logs_text
    assert "[corr-rest-e2e] Downstream REST call service=ledger method=GET path=/api/v1/ledger/accounts status=200" in logs_text
    assert f"[corr-rest-e2e] Downstream REST call service=payments method=POST path=/api/payments/{payment_id}/refund status=200" in logs_text
