"""PayLite AI Agent orchestrating Ollama LLM decisions and MCP tool execution."""

import asyncio
from datetime import datetime, timezone
from decimal import Decimal
import json
import logging
import re
from typing import Any
from uuid import UUID

from pydantic import BaseModel, Field

from app.agent.conversation_manager import (
    ConversationManager,
    ConversationMessage,
    ConversationRecord,
    PendingRefundState,
)
from app.agent.prompt_templates import build_agent_messages
from app.agent.tool_selector import AgentDecision, ToolSelector, ToolValidationError
from app.auth.auth_context import AuthContext
from app.auth.authorization import authorize_tool_execution
from app.clients.exceptions import PayLiteClientError
from app.llm.llm_client import OllamaClient
from app.mcp.client import (
    DiscoveredTool,
    MCPClientInterface,
    MCPToolExecutionResult,
)
from app.schemas.chat import ChatCitation, PendingRefundSummary, ToolCallSummary
from app.schemas.payment import quantize_money

logger = logging.getLogger(__name__)

_TERMINAL_FAILURE_CODES = frozenset(
    {
        "AUTHENTICATION_REQUIRED",
        "PERMISSION_DENIED",
        "MERCHANT_SCOPE_REQUIRED",
        "MERCHANT_ACCESS_DENIED",
        "DOWNSTREAM_TIMEOUT",
        "DOWNSTREAM_UNAVAILABLE",
        "DOWNSTREAM_INVALID_RESPONSE",
    }
)

_CONFIRM_RE = re.compile(
    r"\b(yes|confirm|confirmed|proceed|approve|approved|go ahead|execute)\b",
    flags=re.IGNORECASE,
)
_CANCEL_RE = re.compile(
    r"\b(no|cancel|abort|stop|decline|don't|do not|nevermind|never mind)\b",
    flags=re.IGNORECASE,
)


class AgentResult(BaseModel):
    """Structured outcome produced by `PayLiteAgent.run`."""

    success: bool = True
    message: str
    tool_calls: list[ToolCallSummary] = Field(default_factory=list)
    citations: list[ChatCitation] = Field(default_factory=list)
    pending_refund: PendingRefundSummary | None = None
    error_code: str | None = None


def _is_explicit_confirmation(text: str) -> bool:
    """Return True only when user text explicitly affirms without negation."""
    return bool(_CONFIRM_RE.search(text)) and not bool(_CANCEL_RE.search(text))


def _is_explicit_cancellation(text: str) -> bool:
    """Return True when user text explicitly declines/cancels a pending confirmation."""
    return bool(_CANCEL_RE.search(text))


class PayLiteAgent:
    """Coordinates LLM tool selection, validation, MCP execution, and safe refund confirmation."""

    def __init__(
        self,
        *,
        llm_client: OllamaClient,
        mcp_client: MCPClientInterface,
        conversation_manager: ConversationManager,
        tool_selector: ToolSelector | None = None,
        max_tool_calls: int = 5,
    ) -> None:
        if max_tool_calls <= 0:
            raise ValueError(f"max_tool_calls must be positive, got {max_tool_calls}.")
        self.llm_client = llm_client
        self.mcp_client = mcp_client
        self.conversation_manager = conversation_manager
        self.tool_selector = tool_selector or ToolSelector()
        self.max_tool_calls = max_tool_calls

    async def run(
        self,
        *,
        user_message: str,
        conversation: ConversationRecord,
        auth: AuthContext,
    ) -> AgentResult:
        """Execute one conversational turn using discovered MCP tools and trusted state."""
        discovered_list = await self.mcp_client.list_tools()
        discovered_map: dict[str, DiscoveredTool] = {t.name: t for t in discovered_list}
        tools_prompt = self.tool_selector.format_tools_for_prompt(discovered_list)

        pending = conversation.pending_refund
        if pending is not None and pending.merchant_id != auth.merchant_id:
            pending = None

        # Handle explicit cancellation of a pending refund safely without invoking create_refund.
        if pending is not None and _is_explicit_cancellation(user_message):
            self.conversation_manager.set_pending_refund(
                conversation.conversation_id,
                auth,
                None,
            )
            cancel_msg = (
                f"Cancelled the pending refund request for payment {pending.payment_id}. "
                "No refund was executed."
            )
            self._record_turn(conversation.conversation_id, auth, user_message, cancel_msg, [])
            return AgentResult(success=True, message=cancel_msg)

        # Handle explicit confirmation of a trusted server-side pending refund.
        if pending is not None and _is_explicit_confirmation(user_message):
            return await self._execute_pending_refund_confirmation(
                user_message=user_message,
                conversation=conversation,
                pending=pending,
                auth=auth,
                discovered_map=discovered_map,
            )

        tool_observations: list[dict[str, Any]] = []
        tool_calls_summary: list[ToolCallSummary] = []
        collected_citations: list[ChatCitation] = []
        executed_signatures: set[tuple[str, str]] = set()
        active_pending_summary: PendingRefundSummary | None = (
            self._to_pending_summary(pending) if pending is not None else None
        )

        for step in range(self.max_tool_calls + 1):
            messages = build_agent_messages(
                user_message=user_message,
                tools_description=tools_prompt,
                history=conversation.messages,
                tool_observations=tool_observations,
                pending_refund=pending,
            )
            decision = await asyncio.to_thread(
                self.llm_client.chat_structured,
                messages,
                AgentDecision,
            )

            if decision.action == "final_response":
                final_text = (decision.response or "").strip()
                if not final_text:
                    final_text = (
                        "I could not formulate a complete response. Please try rephrasing your request."
                    )
                self._record_turn(
                    conversation.conversation_id,
                    auth,
                    user_message,
                    final_text,
                    tool_calls_summary,
                )
                return AgentResult(
                    success=True,
                    message=final_text,
                    tool_calls=tool_calls_summary,
                    citations=collected_citations,
                    pending_refund=active_pending_summary,
                )

            if step >= self.max_tool_calls:
                limit_msg = (
                    "I reached the maximum number of tool calls allowed for a single request. "
                    "Please narrow down your request and try again."
                )
                self._record_turn(
                    conversation.conversation_id,
                    auth,
                    user_message,
                    limit_msg,
                    tool_calls_summary,
                )
                return AgentResult(
                    success=False,
                    message=limit_msg,
                    tool_calls=tool_calls_summary,
                    citations=collected_citations,
                    pending_refund=active_pending_summary,
                    error_code="MAX_TOOL_CALLS_REACHED",
                )

            try:
                tool_name, validated_args = self.tool_selector.validate_decision(
                    decision,
                    discovered_map,
                )
            except ToolValidationError as exc:
                logger.warning("Rejected invalid LLM tool call: %s", exc)
                err_msg = (
                    "I could not execute that action because the requested tool or parameters were invalid. "
                    "Please clarify your request."
                )
                self._record_turn(
                    conversation.conversation_id,
                    auth,
                    user_message,
                    err_msg,
                    tool_calls_summary,
                )
                return AgentResult(
                    success=False,
                    message=err_msg,
                    tool_calls=tool_calls_summary,
                    error_code="INVALID_TOOL_CALL",
                )

            signature = (tool_name, json.dumps(validated_args, sort_keys=True))
            if signature in executed_signatures:
                logger.warning("Stopping repeated identical tool call '%s'.", tool_name)
                break
            executed_signatures.add(signature)

            tool_result = await self.mcp_client.call_tool(tool_name, validated_args)
            call_status = self._derive_call_status(tool_result)
            tool_calls_summary.append(
                ToolCallSummary(tool_name=tool_name, status=call_status)
            )

            tool_observations.append(
                {
                    "tool_name": tool_name,
                    "success": tool_result.success,
                    "error_code": tool_result.error_code,
                    "data": tool_result.data,
                    "message": tool_result.message,
                }
            )

            if tool_name == "search_policies" and tool_result.success:
                collected_citations.extend(self._extract_citations(tool_result.data))

            if (
                tool_name == "create_refund"
                and tool_result.success
                and tool_result.data.get("status") == "CONFIRMATION_REQUIRED"
            ):
                pending = self._build_pending_refund(
                    tool_result.data,
                    auth.require_merchant_id(),
                )
                self.conversation_manager.set_pending_refund(
                    conversation.conversation_id,
                    auth,
                    pending,
                )
                active_pending_summary = self._to_pending_summary(pending)

            if not tool_result.success and tool_result.error_code in _TERMINAL_FAILURE_CODES:
                denied_msg = tool_result.message or "Operation could not be completed."
                self._record_turn(
                    conversation.conversation_id,
                    auth,
                    user_message,
                    denied_msg,
                    tool_calls_summary,
                )
                return AgentResult(
                    success=False,
                    message=denied_msg,
                    tool_calls=tool_calls_summary,
                    citations=collected_citations,
                    pending_refund=active_pending_summary,
                    error_code=tool_result.error_code,
                )

            if not tool_result.success:
                # Stop tool loop on failure rather than continuing with fabricated assumptions.
                break

        # Final synthesis pass when loop exited via tool failure or duplicate detection.
        final_messages = build_agent_messages(
            user_message=user_message,
            tools_description=tools_prompt,
            history=conversation.messages,
            tool_observations=tool_observations,
            pending_refund=pending,
        )
        final_decision = await asyncio.to_thread(
            self.llm_client.chat_structured,
            final_messages,
            AgentDecision,
        )
        final_text = (final_decision.response or "").strip()
        if not final_text and tool_observations:
            last_obs = tool_observations[-1]
            final_text = last_obs.get("message") or "Operation could not be completed."

        overall_success = all(tc.status != "error" for tc in tool_calls_summary)
        self._record_turn(
            conversation.conversation_id,
            auth,
            user_message,
            final_text,
            tool_calls_summary,
        )
        return AgentResult(
            success=overall_success,
            message=final_text,
            tool_calls=tool_calls_summary,
            citations=collected_citations,
            pending_refund=active_pending_summary,
            error_code=None if overall_success else (tool_observations[-1].get("error_code") if tool_observations else None),
        )

    async def _execute_pending_refund_confirmation(
        self,
        *,
        user_message: str,
        conversation: ConversationRecord,
        pending: PendingRefundState,
        auth: AuthContext,
        discovered_map: dict[str, DiscoveredTool],
    ) -> AgentResult:
        """Execute a confirmed refund using ONLY the trusted server-side pending state."""
        try:
            authorize_tool_execution(auth, "create_refund")
        except PayLiteClientError as exc:
            self._record_turn(conversation.conversation_id, auth, user_message, exc.detail, [])
            return AgentResult(
                success=False,
                message=exc.detail,
                error_code=exc.code,
                pending_refund=self._to_pending_summary(pending),
            )

        if "create_refund" not in discovered_map:
            err_msg = "Refund tool is currently unavailable on the MCP server."
            self._record_turn(conversation.conversation_id, auth, user_message, err_msg, [])
            return AgentResult(
                success=False,
                message=err_msg,
                error_code="TOOL_UNAVAILABLE",
            )

        # Let LLM inspect the confirmation turn first to catch any user-requested parameter mismatch.
        messages = build_agent_messages(
            user_message=user_message,
            tools_description=self.tool_selector.format_tools_for_prompt(
                list(discovered_map.values())
            ),
            history=conversation.messages,
            tool_observations=[],
            pending_refund=pending,
        )
        decision = await asyncio.to_thread(
            self.llm_client.chat_structured,
            messages,
            AgentDecision,
        )

        # Guard against mismatched payment_id or amount if the LLM specified them.
        if decision.action == "tool_call" and decision.tool_name == "create_refund":
            req_pid = decision.arguments.get("payment_id")
            if req_pid is not None and str(req_pid).strip() != str(pending.payment_id):
                msg = (
                    f"Confirmation rejected: requested payment {req_pid} does not match "
                    f"pending refund payment {pending.payment_id}."
                )
                self._record_turn(conversation.conversation_id, auth, user_message, msg, [])
                return AgentResult(
                    success=False,
                    message=msg,
                    error_code="CONFIRMATION_MISMATCH",
                    pending_refund=self._to_pending_summary(pending),
                )

            req_amt = decision.arguments.get("amount")
            if req_amt is not None:
                try:
                    if quantize_money(str(req_amt)) != pending.amount:
                        msg = (
                            "Confirmation rejected: refund amount cannot be altered during confirmation. "
                            "Please initiate a new refund request."
                        )
                        self._record_turn(conversation.conversation_id, auth, user_message, msg, [])
                        return AgentResult(
                            success=False,
                            message=msg,
                            error_code="CONFIRMATION_MISMATCH",
                            pending_refund=self._to_pending_summary(pending),
                        )
                except (TypeError, ValueError):
                    pass

        if datetime.now(timezone.utc) >= pending.expires_at:
            self.conversation_manager.set_pending_refund(
                conversation.conversation_id,
                auth,
                None,
            )

        tool_result = await self.mcp_client.call_tool(
            "create_refund",
            {
                "payment_id": str(pending.payment_id),
                "confirmation_token": pending.confirmation_token,
            },
        )
        call_status = self._derive_call_status(tool_result)
        summary = [ToolCallSummary(tool_name="create_refund", status=call_status)]

        if tool_result.success:
            self.conversation_manager.set_pending_refund(
                conversation.conversation_id,
                auth,
                None,
            )
            refund_id = tool_result.data.get("refund_id", "")
            amount = tool_result.data.get("amount", f"{pending.amount:.2f}")
            currency = tool_result.data.get("currency", pending.currency)
            msg = (
                tool_result.message
                or f"Refund {refund_id} for {amount} {currency} on payment {pending.payment_id} was processed."
            )
            self._record_turn(conversation.conversation_id, auth, user_message, msg, summary)
            return AgentResult(
                success=True,
                message=msg,
                tool_calls=summary,
            )

        # Clear stale expired/used/invalid tokens; preserve on transient backend error.
        if tool_result.error_code in {
            "CONFIRMATION_TOKEN_EXPIRED",
            "INVALID_CONFIRMATION_TOKEN",
            "CONFIRMATION_TOKEN_ALREADY_USED",
        }:
            self.conversation_manager.set_pending_refund(
                conversation.conversation_id,
                auth,
                None,
            )
            still_pending = None
        else:
            still_pending = self._to_pending_summary(pending)

        err_msg = tool_result.message or "Refund execution failed. Please try initiating the refund again."
        self._record_turn(conversation.conversation_id, auth, user_message, err_msg, summary)
        return AgentResult(
            success=False,
            message=err_msg,
            tool_calls=summary,
            error_code=tool_result.error_code,
            pending_refund=still_pending,
        )

    def _record_turn(
        self,
        conversation_id: UUID,
        auth: AuthContext,
        user_message: str,
        assistant_message: str,
        tool_calls: list[ToolCallSummary],
    ) -> None:
        to_append = [ConversationMessage(role="user", content=user_message)]
        for tc in tool_calls:
            to_append.append(
                ConversationMessage(
                    role="tool",
                    content=f"Invoked {tc.tool_name} ({tc.status})",
                    tool_name=tc.tool_name,
                    tool_status=tc.status,
                )
            )
        to_append.append(ConversationMessage(role="assistant", content=assistant_message))
        self.conversation_manager.append_messages(conversation_id, auth, to_append)

    @staticmethod
    def _derive_call_status(result: MCPToolExecutionResult) -> str:
        if not result.success:
            return "error"
        if result.data.get("status") == "CONFIRMATION_REQUIRED":
            return "confirmation_required"
        return "success"

    @staticmethod
    def _extract_citations(data: dict[str, Any]) -> list[ChatCitation]:
        citations: list[ChatCitation] = []
        for raw in data.get("sources", []):
            if isinstance(raw, dict) and "source" in raw and "chunk_id" in raw:
                citations.append(
                    ChatCitation(
                        source=str(raw["source"]),
                        page_number=raw.get("page_number"),
                        chunk_id=str(raw["chunk_id"]),
                        source_reference=int(raw.get("source_reference", 1)),
                    )
                )
        return citations

    @staticmethod
    def _build_pending_refund(data: dict[str, Any], merchant_id: UUID) -> PendingRefundState:
        return PendingRefundState(
            payment_id=UUID(str(data["payment_id"])),
            amount=quantize_money(str(data["amount"])),
            currency=str(data["currency"]),
            refund_type=str(data.get("refund_type", "FULL")),
            confirmation_token=str(data["confirmation_token"]),
            expires_at=datetime.fromisoformat(str(data["expires_at"])),
            merchant_id=merchant_id,
        )

    @staticmethod
    def _to_pending_summary(pending: PendingRefundState) -> PendingRefundSummary:
        return PendingRefundSummary(
            payment_id=str(pending.payment_id),
            amount=f"{pending.amount:.2f}",
            currency=pending.currency,
            refund_type=pending.refund_type,
            expires_at=pending.expires_at,
        )
