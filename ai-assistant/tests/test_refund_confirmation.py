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


@pytest.mark.asyncio
async def test_agent_rejects_invalid_refund_amounts_before_confirmation_and_clears_stale_pending(
    tmp_path: Path,
) -> None:
    import json

    mcp_client, conv_manager, auth_provider, payment_client, deps = _build_refund_env(tmp_path)
    auth = auth_provider.get_current_auth_context()

    # Set up a 10000.00 payment with two processed partial refunds (4000 + 3000 = 7000, remaining 3000.00)
    # and a 4000.00 captured payment while merchant wallet balance is lower (1200.00).
    partial_pid = "7409a2f6-517c-4bd8-9498-840d78019983"
    captured_pid = "a1000000-0000-4000-8000-000000000082"
    payment_client.data_file.write_text(
        json.dumps(
            {
                "payments": [
                    {
                        "payment_id": partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-81",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:05:00Z",
                    },
                    {
                        "payment_id": captured_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "4000.00",
                        "currency": "INR",
                        "payment_method": "UPI",
                        "status": "CAPTURED",
                        "merchant_reference": "ORD-82",
                        "decline_code": None,
                        "card_last_four": None,
                        "platform_fee": "40.00",
                        "created_at": "2026-12-10T11:00:00Z",
                        "updated_at": "2026-12-10T11:05:00Z",
                    },
                ],
                "refunds": [
                    {
                        "refund_id": "e1000000-0000-4000-8000-000000000081",
                        "payment_id": partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "4000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "seed-81",
                        "reason": "Earlier partial 1",
                        "created_at": "2026-12-10T10:03:00Z",
                    },
                    {
                        "refund_id": "e1000000-0000-4000-8000-000000000082",
                        "payment_id": partial_pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "3000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "seed-82",
                        "reason": "Earlier partial 2",
                        "created_at": "2026-12-10T10:05:00Z",
                    },
                ],
            }
        ),
        encoding="utf-8",
    )
    deps.ledger_client.data_file.write_text(
        json.dumps(
            {
                "accounts": [
                    {
                        "account_id": "d1000000-0000-4000-8000-000000000001",
                        "merchant_id": str(MERCHANT_1_ID),
                        "currency": "INR",
                        "available_balance": "1200.00",
                        "updated_at": "2026-12-10T12:00:00Z",
                    }
                ],
                "transactions": [],
            }
        ),
        encoding="utf-8",
    )

    captured_prompts: list[str] = []

    class CapturingScriptedLLM(ScriptedLLM):
        def chat_structured(self, messages, schema_model, **kwargs):
            for msg in messages:
                captured_prompts.append(str(msg.get("content", "")))
            return super().chat_structured(messages, schema_model, **kwargs)

    async with mcp_client:
        # 1. Invalid refund of 5000 when 3000 remaining (7000 already refunded) -> rejected immediately before confirmation.
        llm_excess = CapturingScriptedLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": partial_pid, "amount": 5000},
                )
            ]
        )
        agent = PayLiteAgent(llm_client=llm_excess, mcp_client=mcp_client, conversation_manager=conv_manager)
        conv = conv_manager.get_or_create(None, auth)

        res_excess = await agent.run(
            user_message=f"Make refund of 5000 for payment id: {partial_pid}",
            conversation=conv,
            auth=auth,
        )
        assert res_excess.success is False
        assert res_excess.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
        assert res_excess.pending_refund is None
        assert conv_manager.get_history(conv.conversation_id, auth).pending_refund is None
        assert deps.confirmation_service._records == {}
        assert res_excess.message == (
            "This payment has only ₹3,000.00 remaining refundable. "
            "₹7,000.00 has already been refunded. "
            "Your requested refund of ₹5,000.00 exceeds the remaining refundable amount."
        )

        # 2. Valid partial refund of 2000 (<= 3000 remaining, even when wallet balance is 1200) creates confirmation.
        agent.llm_client = CapturingScriptedLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": partial_pid, "amount": "2000.00"},
                ),
                AgentDecision(
                    action="final_response",
                    response="I can refund ₹2,000 for this payment. Would you like me to proceed?",
                ),
            ]
        )
        res_valid = await agent.run(
            user_message=f"Make refund of 2000 for payment id: {partial_pid}",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert res_valid.success is True
        assert res_valid.pending_refund is not None
        assert res_valid.pending_refund.amount == "2000.00"
        assert res_valid.message == "I can refund ₹2,000 for this payment. Would you like me to proceed?"
        issued_token = next(iter(deps.confirmation_service._records.keys()))
        assert issued_token not in "\n".join(captured_prompts)

        # 3. Unrelated query (get_balance) preserves pending_refund.
        agent.llm_client = CapturingScriptedLLM(
            [
                AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                AgentDecision(action="final_response", response="Your balance is 1200.00 INR."),
            ]
        )
        res_unrelated = await agent.run(
            user_message="What is my balance?",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert res_unrelated.pending_refund is not None

        # 4. A new invalid refund request clears the stale pending_refund.
        agent.llm_client = CapturingScriptedLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": partial_pid, "amount": "9000.00"},
                )
            ]
        )
        res_new_invalid = await agent.run(
            user_message=f"Actually refund 9000 on {partial_pid}",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert res_new_invalid.success is False
        assert res_new_invalid.pending_refund is None
        assert conv_manager.get_history(conv.conversation_id, auth).pending_refund is None

        # 5. Cancellation returns the exact friendly message.
        agent.llm_client = CapturingScriptedLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": partial_pid, "amount": "500.00"},
                ),
                AgentDecision(
                    action="final_response",
                    response="I can refund ₹500 for this payment. Would you like me to proceed?",
                ),
            ]
        )
        await agent.run(
            user_message=f"Refund 500 on {partial_pid}",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        cancel_res = await agent.run(
            user_message="Cancel",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert cancel_res.success is True
        assert cancel_res.pending_refund is None
        assert cancel_res.message == "No problem! I've cancelled the refund request. No refund was processed."

        # 6. Second refund invalidating a pending confirmation rejects at final execution and clears pending_refund.
        agent.llm_client = CapturingScriptedLLM(
            [
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": partial_pid, "amount": "2500.00"},
                ),
                AgentDecision(
                    action="final_response",
                    response="I can refund ₹2,500 for this payment. Would you like me to proceed?",
                ),
                AgentDecision(
                    action="tool_call",
                    tool_name="create_refund",
                    arguments={"payment_id": partial_pid},
                ),
            ]
        )
        await agent.run(
            user_message=f"Refund 2500 on {partial_pid}",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        payment_client.create_refund(
            partial_pid,
            MERCHANT_1_ID,
            Decimal("1000.00"),
            idempotency_key="intervening-refund",
        )
        confirm_stale = await agent.run(
            user_message="Yes, confirm",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert confirm_stale.success is False
        assert confirm_stale.error_code == "INSUFFICIENT_REFUNDABLE_AMOUNT"
        assert confirm_stale.pending_refund is None
        assert conv_manager.get_history(conv.conversation_id, auth).pending_refund is None


@pytest.mark.asyncio
async def test_agent_full_refund_flow_two_partial_refunds_reject_and_confirm(
    tmp_path: Path,
) -> None:
    import json

    mcp_client, conv_manager, auth_provider, payment_client, deps = _build_refund_env(tmp_path)
    auth = auth_provider.get_current_auth_context()
    pid = "c2000000-0000-4000-8000-000000000010"

    payment_client.data_file.write_text(
        json.dumps(
            {
                "payments": [
                    {
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-10K",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "150.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:10:00Z",
                    }
                ],
                "refunds": [
                    {
                        "refund_id": "f2000000-0000-4000-8000-000000000001",
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "2000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "part-1",
                        "reason": "Partial 1",
                        "created_at": "2026-12-10T10:05:00Z",
                    },
                    {
                        "refund_id": "f2000000-0000-4000-8000-000000000002",
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "2000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "part-2",
                        "reason": "Partial 2",
                        "created_at": "2026-12-10T10:10:00Z",
                    },
                ],
            }
        ),
        encoding="utf-8",
    )

    expected_confirm_msg = (
        "The total payment was ₹10,000.00. You have already received ₹4,000.00 in refunds. "
        "The remaining refundable amount is ₹6,000.00. Would you like me to proceed with a refund of ₹6,000.00?"
    )

    async with mcp_client:
        # 1. Request full refund without amount -> asks confirmation for exact remaining ₹6,000.00, then user rejects.
        llm = ScriptedLLM(
            [
                AgentDecision(action="tool_call", tool_name="create_refund", arguments={"payment_id": pid}),
                AgentDecision(action="final_response", response=expected_confirm_msg),
            ]
        )
        agent = PayLiteAgent(llm_client=llm, mcp_client=mcp_client, conversation_manager=conv_manager)
        conv = conv_manager.get_or_create(None, auth)

        ask_res = await agent.run(
            user_message=f"Refund full amount for payment ID: {pid}",
            conversation=conv,
            auth=auth,
        )
        assert ask_res.success is True
        assert ask_res.pending_refund is not None
        assert ask_res.pending_refund.amount == "6000.00"
        assert ask_res.message == expected_confirm_msg

        reject_res = await agent.run(
            user_message="No, cancel",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert reject_res.success is True
        assert reject_res.pending_refund is None
        assert payment_client.get_payment_status(pid, MERCHANT_1_ID).status == PaymentStatus.PARTIALLY_REFUNDED

        # 2. Request full refund again -> confirm -> executes exact ₹6,000.00 and settles as REFUNDED.
        agent.llm_client = ScriptedLLM(
            [
                AgentDecision(action="tool_call", tool_name="create_refund", arguments={"payment_id": pid}),
                AgentDecision(action="final_response", response=expected_confirm_msg),
                AgentDecision(action="tool_call", tool_name="create_refund", arguments={"payment_id": pid}),
                AgentDecision(
                    action="final_response",
                    response="Your refund of ₹6,000.00 has been processed successfully!",
                ),
            ]
        )
        await agent.run(
            user_message=f"Refund full amount for payment ID: {pid}",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        confirm_res = await agent.run(
            user_message="Confirm",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert confirm_res.success is True
        assert confirm_res.pending_refund is None
        assert payment_client.get_payment_status(pid, MERCHANT_1_ID).status == PaymentStatus.REFUNDED
        assert payment_client.get_refund_summary(pid, MERCHANT_1_ID).remaining_refundable_amount == Decimal("0.00")


@pytest.mark.asyncio
@pytest.mark.parametrize("affirmative", ["yes", "confirm", "proceed", "ok", "sure"])
async def test_agent_affirmative_responses_execute_directly_without_reconfirming(
    tmp_path: Path,
    affirmative: str,
) -> None:
    mcp_client, conv_manager, auth_provider, payment_client, _ = _build_refund_env(tmp_path)
    auth = auth_provider.get_current_auth_context()

    async with mcp_client:
        agent = PayLiteAgent(
            llm_client=ScriptedLLM(
                [
                    AgentDecision(
                        action="tool_call",
                        tool_name="create_refund",
                        arguments={"payment_id": P1_CAPTURED, "amount": "300.00"},
                    ),
                    AgentDecision(
                        action="final_response",
                        response="I can refund ₹300.00 for this payment. Would you like me to proceed?",
                    ),
                    # Even if LLM proposes final_response on the confirmation turn,
                    # _execute_pending_refund_confirmation executes the refund directly once.
                    AgentDecision(
                        action="final_response",
                        response="Refund confirmed.",
                    ),
                ]
            ),
            mcp_client=mcp_client,
            conversation_manager=conv_manager,
        )
        conv = conv_manager.get_or_create(None, auth)

        ask_res = await agent.run(
            user_message=f"Refund 300 on {P1_CAPTURED}",
            conversation=conv,
            auth=auth,
        )
        assert ask_res.success is True
        assert ask_res.pending_refund is not None
        assert ask_res.pending_refund.amount == "300.00"

        exec_res = await agent.run(
            user_message=affirmative,
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert exec_res.success is True
        assert exec_res.pending_refund is None
        assert len(exec_res.tool_calls) == 1
        assert exec_res.tool_calls[0].tool_name == "create_refund"
        assert exec_res.tool_calls[0].status == "success"
        assert "processed successfully" in exec_res.message.lower()
        assert payment_client.get_remaining_refundable_amount(P1_CAPTURED, MERCHANT_1_ID) == Decimal("1200.00")


@pytest.mark.asyncio
@pytest.mark.parametrize("negative", ["no", "cancel", "reject"])
async def test_agent_negative_responses_cancel_pending_refund(
    tmp_path: Path,
    negative: str,
) -> None:
    mcp_client, conv_manager, auth_provider, payment_client, _ = _build_refund_env(tmp_path)
    auth = auth_provider.get_current_auth_context()

    async with mcp_client:
        agent = PayLiteAgent(
            llm_client=ScriptedLLM(
                [
                    AgentDecision(
                        action="tool_call",
                        tool_name="create_refund",
                        arguments={"payment_id": P1_CAPTURED, "amount": "300.00"},
                    ),
                    AgentDecision(
                        action="final_response",
                        response="I can refund ₹300.00 for this payment. Would you like me to proceed?",
                    ),
                ]
            ),
            mcp_client=mcp_client,
            conversation_manager=conv_manager,
        )
        conv = conv_manager.get_or_create(None, auth)
        ask_res = await agent.run(
            user_message=f"Refund 300 on {P1_CAPTURED}",
            conversation=conv,
            auth=auth,
        )
        assert ask_res.pending_refund is not None

        cancel_res = await agent.run(
            user_message=negative,
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert cancel_res.success is True
        assert cancel_res.pending_refund is None
        assert cancel_res.tool_calls == []
        assert cancel_res.message == "No problem! I've cancelled the refund request. No refund was processed."
        assert payment_client.get_remaining_refundable_amount(P1_CAPTURED, MERCHANT_1_ID) == Decimal("1500.00")


@pytest.mark.asyncio
async def test_agent_ignores_unrelated_or_missing_pending_and_verifies_35400_full_refund(
    tmp_path: Path,
) -> None:
    import json
    from app.agent.agent import _is_explicit_cancellation, _is_explicit_confirmation

    # Unrelated / inquisitive messages must not confirm, and bare affirmatives without pending must not refund.
    assert _is_explicit_confirmation("yes") is True
    assert _is_explicit_confirmation("confirm") is True
    assert _is_explicit_confirmation("proceed") is True
    assert _is_explicit_confirmation("Yes, what is my balance?") is False
    assert _is_explicit_confirmation("Check payment status?") is False
    assert _is_explicit_cancellation("no") is True
    assert _is_explicit_cancellation("cancel") is True
    assert _is_explicit_cancellation("reject") is True
    assert _is_explicit_cancellation("Can I cancel later?") is False

    mcp_client, conv_manager, auth_provider, payment_client, deps = _build_refund_env(tmp_path)
    auth = auth_provider.get_current_auth_context()
    pid = "35400000-0000-4000-8000-000000035400"

    # Seed ₹35,400.00 payment with two partial refunds (₹10,000 + ₹5,400 = ₹15,400 refunded, ₹20,000 remaining).
    payment_client.data_file.write_text(
        json.dumps(
            {
                "payments": [
                    {
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "35400.00",
                        "currency": "INR",
                        "payment_method": "CARD",
                        "status": "PARTIALLY_REFUNDED",
                        "merchant_reference": "ORD-35400",
                        "decline_code": None,
                        "card_last_four": "4242",
                        "platform_fee": "531.00",
                        "created_at": "2026-12-10T10:00:00Z",
                        "updated_at": "2026-12-10T10:10:00Z",
                    }
                ],
                "refunds": [
                    {
                        "refund_id": "e3540000-0000-4000-8000-000000000001",
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "10000.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "seed-35400-1",
                        "reason": "Partial 1",
                        "created_at": "2026-12-10T10:05:00Z",
                    },
                    {
                        "refund_id": "e3540000-0000-4000-8000-000000000002",
                        "payment_id": pid,
                        "merchant_id": str(MERCHANT_1_ID),
                        "amount": "5400.00",
                        "currency": "INR",
                        "status": "PROCESSED",
                        "idempotency_key": "seed-35400-2",
                        "reason": "Partial 2",
                        "created_at": "2026-12-10T10:10:00Z",
                    },
                ],
            }
        ),
        encoding="utf-8",
    )

    async with mcp_client:
        # 1. With NO pending confirmation, replying "yes" does NOT execute any refund.
        agent = PayLiteAgent(
            llm_client=ScriptedLLM(
                [AgentDecision(action="final_response", response="Please let me know what you would like to do.")]
            ),
            mcp_client=mcp_client,
            conversation_manager=conv_manager,
        )
        conv = conv_manager.get_or_create(None, auth)
        no_pending_res = await agent.run(user_message="yes", conversation=conv, auth=auth)
        assert no_pending_res.tool_calls == []
        assert payment_client.get_refund_summary(pid, MERCHANT_1_ID).remaining_refundable_amount == Decimal("20000.00")

        # 2. Request full refund -> single confirmation created for ₹20,000.00;
        #    unrelated message ("Yes, what is my balance?") does NOT confirm;
        #    then replying "yes" executes immediately (no 2nd confirmation).
        agent.llm_client = ScriptedLLM(
            [
                AgentDecision(action="tool_call", tool_name="create_refund", arguments={"payment_id": pid}),
                AgentDecision(
                    action="final_response",
                    response=(
                        "The total payment was ₹35,400.00. You have already received ₹15,400.00 in refunds. "
                        "The remaining refundable amount is ₹20,000.00. Would you like me to proceed with a refund of ₹20,000.00?"
                    ),
                ),
                AgentDecision(action="tool_call", tool_name="get_balance", arguments={"currency": "INR"}),
                AgentDecision(action="final_response", response="Your balance is 2128.00 INR."),
                AgentDecision(action="tool_call", tool_name="create_refund", arguments={"payment_id": pid}),
            ]
        )
        ask_res = await agent.run(
            user_message=f"Refund full amount for payment ID: {pid}",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert ask_res.success is True
        assert ask_res.pending_refund is not None
        assert ask_res.pending_refund.amount == "20000.00"

        unrelated_res = await agent.run(
            user_message="Yes, what is my balance?",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert unrelated_res.pending_refund is not None
        assert payment_client.get_refund_summary(pid, MERCHANT_1_ID).remaining_refundable_amount == Decimal("20000.00")

        confirm_yes = await agent.run(
            user_message="yes",
            conversation=conv_manager.get_history(conv.conversation_id, auth),
            auth=auth,
        )
        assert confirm_yes.success is True
        assert confirm_yes.pending_refund is None
        assert [tc.tool_name for tc in confirm_yes.tool_calls] == ["create_refund"]
        assert confirm_yes.tool_calls[0].status == "success"
        assert "₹20,000.00" in confirm_yes.message

        # 3. get_payment_status now reports ₹35,400.00 total refunded and ₹0.00 remaining refundable.
        from app.mcp.tools.get_payment_status import execute_get_payment_status

        status_res = execute_get_payment_status(pid, deps)
        assert status_res.success is True
        assert status_res.status == "REFUNDED"
        assert status_res.amount == "35400.00"
        assert status_res.already_refunded_amount == "35400.00"
        assert status_res.remaining_refundable_amount == "0.00"
        assert "₹35,400.00" in (status_res.message or "")
        assert "₹0.00" in (status_res.message or "")
