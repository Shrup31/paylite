"""Tests for end-to-end agent refund confirmation safety and isolation."""

from datetime import datetime, timedelta, timezone
from decimal import Decimal
from pathlib import Path
import shutil

import pytest

from app.agent.agent import PayLiteAgent
from app.agent.conversation_manager import InMemoryConversationManager
from app.agent.tool_selector import AgentDecision
from app.auth.auth_context import StaticAuthContextProvider
from app.clients.exceptions import MerchantAccessDeniedError, MockDataError
from app.clients.ledger_client import MockLedgerClient
from app.clients.payment_client import MockPaymentClient
from app.config.settings import Settings
from app.mcp.client import PayLiteMCPClient
from app.mcp.confirmation import InMemoryRefundConfirmationService
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.schemas.payment import PaymentStatus
from tests.mcp_helpers import MERCHANT_1_ID, MERCHANT_2_ID, StubQueryService, make_auth_context

ROOT_TOOLS = Path(__file__).resolve().parents[2] / "tools"
P1_CAPTURED = "a1000000-0000-4000-8000-000000000001"
P1_PARTIAL = "a1000000-0000-4000-8000-000000000002"


class ScriptedLLM:
    def __init__(self, decisions: list[AgentDecision]) -> None:
        self._decisions = list(decisions)
        self._idx = 0

    def chat_structured(self, messages, schema_model, **kwargs):
        d = self._decisions[min(self._idx, len(self._decisions) - 1)]
        self._idx += 1
        return d


def _build_refund_env(tmp_path: Path, clock=None):
    tools_dir = tmp_path / "tools"
    tools_dir.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_dir / name)

    auth_provider = StaticAuthContextProvider(make_auth_context(MERCHANT_1_ID))
    conf_service = InMemoryRefundConfirmationService(ttl_seconds=60, clock=clock)
    payment_client = MockPaymentClient(tools_dir / "mock_payments.json")
    deps = MCPDependencies(
        settings=Settings(mock_data_dir=tools_dir),
        query_service=StubQueryService(),
        payment_client=payment_client,
        ledger_client=MockLedgerClient(tools_dir / "mock_ledger.json"),
        auth_provider=auth_provider,
        confirmation_service=conf_service,
    )
    server = create_mcp_server(deps=deps)
    mcp_client = PayLiteMCPClient(transport="in_memory", server=server)
    conv_manager = InMemoryConversationManager(history_limit=20)
    return mcp_client, conv_manager, auth_provider, payment_client, deps


@pytest.mark.asyncio
async def test_agent_two_step_refund_confirmation_and_cancellation(tmp_path: Path) -> None:
    mcp_client, conv_manager, auth_provider, payment_client, _ = _build_refund_env(tmp_path)
    auth = auth_provider.get_current_auth_context()

    async with mcp_client:
        llm = ScriptedLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": P1_CAPTURED, "amount": "500.00"},
                ),
                AgentDecision(
                    action="final_response",
                    response="Please confirm if you want to refund 500.00 INR for this payment.",
                ),
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": P1_CAPTURED},
                ),
            ]
        )
        agent = PayLiteAgent(llm_client=llm, mcp_client=mcp_client, conversation_manager=conv_manager)
        conv = conv_manager.get_or_create(None, auth)

        # Step 1: Requests confirmation without executing refund
        step1 = await agent.run(
            user_message=f"Refund 500 INR on {P1_CAPTURED}",
            conversation=conv,
            auth=auth,
        )
        assert step1.success is True
        assert step1.pending_refund is not None
        assert step1.pending_refund.amount == "500.00"
        assert payment_client.get_payment_status(P1_CAPTURED, MERCHANT_1_ID).status == PaymentStatus.CAPTURED

        # Cancel flow clears pending state without refunding
        cancel_res = await agent.run(
            user_message="No, cancel it",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert cancel_res.success is True
        assert cancel_res.pending_refund is None
        assert payment_client.get_payment_status(P1_CAPTURED, MERCHANT_1_ID).status == PaymentStatus.CAPTURED

        # Re-initiate and confirm
        llm._idx = 0
        await agent.run(
            user_message=f"Refund 500 INR on {P1_CAPTURED}",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        step2 = await agent.run(
            user_message="Yes, confirm the refund",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert step2.success is True
        assert step2.tool_calls[0].status == "success"
        assert payment_client.get_payment_status(P1_CAPTURED, MERCHANT_1_ID).status == PaymentStatus.PARTIALLY_REFUNDED
        assert payment_client.get_remaining_refundable_amount(P1_CAPTURED, MERCHANT_1_ID) == Decimal("1000.00")


@pytest.mark.asyncio
async def test_agent_rejects_expired_mismatched_and_cross_merchant_confirmations(tmp_path: Path) -> None:
    now = [datetime(2026, 12, 14, 15, 0, 0, tzinfo=timezone.utc)]
    mcp_client, conv_manager, auth_provider, payment_client, _ = _build_refund_env(
        tmp_path, clock=lambda: now[0]
    )
    auth1 = auth_provider.get_current_auth_context()
    auth2 = make_auth_context(MERCHANT_2_ID)

    async with mcp_client:
        # 1. LLM attempts to spoof confirmation_token without Step 1 -> stripped, runs Step 1 instead.
        llm_spoof = ScriptedLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": P1_CAPTURED, "amount": "200.00", "confirmation_token": "fake"},
                ),
                AgentDecision(action="final_response", response="Please confirm the 200.00 INR refund."),
            ]
        )
        agent = PayLiteAgent(llm_client=llm_spoof, mcp_client=mcp_client, conversation_manager=conv_manager)
        conv = conv_manager.get_or_create(None, auth1)
        res1 = await agent.run(user_message=f"Refund 200 on {P1_CAPTURED}", conversation=conv, auth=auth1)
        assert res1.pending_refund is not None
        assert payment_client.get_payment_status(P1_CAPTURED, MERCHANT_1_ID).status == PaymentStatus.CAPTURED

        # 2. Mismatched payment ID during confirmation -> rejected
        agent.llm_client = ScriptedLLM(
            [AgentDecision(action="tool_call", tool_name="create_refund", arguments={"payment_id": P1_PARTIAL})]
        )
        mismatch_pid = await agent.run(
            user_message="Yes, confirm",
            conversation=conv_manager.get_history(conv.conversation_id, auth1),
            auth=auth1,
        )
        assert mismatch_pid.success is False
        assert mismatch_pid.error_code == "CONFIRMATION_MISMATCH"

        # 3. Mismatched amount during confirmation -> rejected
        agent.llm_client = ScriptedLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": P1_CAPTURED, "amount": "999.00"},
                )
            ]
        )
        mismatch_amt = await agent.run(
            user_message="Yes, confirm",
            conversation=conv_manager.get_history(conv.conversation_id, auth1),
            auth=auth1,
        )
        assert mismatch_amt.success is False
        assert mismatch_amt.error_code == "CONFIRMATION_MISMATCH"

        # 4. Cross-merchant confirmation attempt blocked by conversation ownership
        with pytest.raises(MerchantAccessDeniedError):
            conv_manager.get_history(conv.conversation_id, auth2)

        # 5. Expired token rejected when clock advances past TTL
        now[0] = now[0] + timedelta(seconds=61)
        agent.llm_client = ScriptedLLM(
            [AgentDecision(action="tool_call", tool_name="create_refund", arguments={"payment_id": P1_CAPTURED})]
        )
        expired_res = await agent.run(
            user_message="Yes, confirm",
            conversation=conv_manager.get_history(conv.conversation_id, auth1),
            auth=auth1,
        )
        assert expired_res.success is False
        assert expired_res.error_code == "CONFIRMATION_TOKEN_EXPIRED"
        assert payment_client.get_payment_status(P1_CAPTURED, MERCHANT_1_ID).status == PaymentStatus.CAPTURED


@pytest.mark.asyncio
async def test_agent_handles_failed_refund_execution(tmp_path: Path) -> None:
    mcp_client, conv_manager, auth_provider, _, deps = _build_refund_env(tmp_path)
    auth = auth_provider.get_current_auth_context()
    real_pc = deps.payment_client

    async with mcp_client:
        agent = PayLiteAgent(
            llm_client=ScriptedLLM(
                [
                    AgentDecision(
                        action="tool_call",
                        tool_name="create_refund",
                        arguments={"payment_id": P1_CAPTURED, "amount": "100.00"},
                    ),
                    AgentDecision(action="final_response", response="Confirm 100.00 INR refund?"),
                    AgentDecision(
                        action="tool_call",
                        tool_name="create_refund",
                        arguments={"payment_id": P1_CAPTURED},
                    ),
                ]
            ),
            mcp_client=mcp_client,
            conversation_manager=conv_manager,
        )
        conv = conv_manager.get_or_create(None, auth)
        await agent.run(user_message=f"Refund 100 on {P1_CAPTURED}", conversation=conv, auth=auth)

        class FailingRefundClient:
            def __getattr__(self, name: str):
                return getattr(real_pc, name)

            def create_refund(self, *args, **kwargs):
                raise MockDataError("Disk write error")

        deps.payment_client = FailingRefundClient()
        failed_res = await agent.run(
            user_message="Yes, confirm",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert failed_res.success is False
        assert failed_res.error_code == "MOCK_DATA_ERROR"
