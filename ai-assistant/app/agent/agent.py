"""PayLite AI Agent orchestrating Ollama LLM decisions and MCP tool execution."""

import asyncio
from datetime import datetime, timezone
import logging
import re
import time
from typing import Any
from uuid import UUID

from pydantic import BaseModel, Field

from app.agent.conversation_manager import (
    ConversationManager,
    ConversationMessage,
    ConversationRecord,
    PendingRefundState,
)
from app.agent.prompt_templates import (
    build_agent_messages,
    build_final_synthesis_messages,
)
from app.agent.tool_selector import (
    AgentDecision,
    FinalAgentResponse,
    ToolSelector,
    ToolValidationError,
    build_tool_signature,
)
from app.auth.auth_context import AuthContext
from app.auth.authorization import authorize_tool_execution
from app.clients.exceptions import PayLiteClientError
from app.llm.llm_client import OllamaClient
from app.mcp.client import (
    DiscoveredTool,
    MCPClientInterface,
    MCPToolExecutionError,
    MCPToolExecutionResult,
)
from app.mcp.tools.search_policies import agent_retrieval_only_scope
from app.rag.citation_handler import CitationHandler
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
    r"\b(yes|yeah|yep|yup|ok|okay|sure|alright|confirm|confirmed|proceed|approve|approved|go ahead|execute|do it)\b",
    flags=re.IGNORECASE,
)
_CANCEL_RE = re.compile(
    r"\b(no|nope|nah|cancel|cancelled|canceled|reject|rejected|abort|stop|decline|declined|don't|do not|nevermind|never mind)\b",
    flags=re.IGNORECASE,
)
_NON_CONFIRM_INTENT_RE = re.compile(
    r"\b(balance|status|history|policy|policies|recent|list|invoice|invoices|ledger|what|why|how|when|which|where|different|instead|change)\b",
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
    """Return True only when user text explicitly affirms without negation or unrelated query intent."""
    if "?" in text:
        return False
    if _CANCEL_RE.search(text):
        return False
    if _NON_CONFIRM_INTENT_RE.search(text):
        return False
    return bool(_CONFIRM_RE.search(text))


def _is_explicit_cancellation(text: str) -> bool:
    """Return True when user text explicitly declines/rejects/cancels a pending confirmation."""
    if "?" in text:
        return False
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
        max_history_messages: int = 8,
    ) -> None:
        if max_tool_calls <= 0:
            raise ValueError(f"max_tool_calls must be positive, got {max_tool_calls}.")
        if max_history_messages < 0:
            raise ValueError(
                f"max_history_messages must be non-negative, got {max_history_messages}."
            )
        self.llm_client = llm_client
        self.mcp_client = mcp_client
        self.conversation_manager = conversation_manager
        self.tool_selector = tool_selector or ToolSelector()
        self.max_tool_calls = max_tool_calls
        self.max_history_messages = max_history_messages

    async def run(
        self,
        *,
        user_message: str,
        conversation: ConversationRecord,
        auth: AuthContext,
    ) -> AgentResult:
        """Execute one conversational turn using discovered MCP tools and trusted state."""
        turn_start = time.perf_counter()
        llm_requests = 0
        planning_ms = 0.0
        final_generation_ms = 0.0
        tool_timings: list[dict[str, Any]] = []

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
            cancel_msg = "No problem! I've cancelled the refund request. No refund was processed."
            self._record_turn(conversation.conversation_id, auth, user_message, cancel_msg, [])
            self._log_turn_metrics(
                conversation_id=conversation.conversation_id,
                total_ms=(time.perf_counter() - turn_start) * 1000.0,
                planning_ms=0.0,
                final_generation_ms=0.0,
                llm_requests=0,
                tool_timings=[],
            )
            return AgentResult(success=True, message=cancel_msg)

        # Handle explicit confirmation of a trusted server-side pending refund.
        if pending is not None and _is_explicit_confirmation(user_message):
            return await self._execute_pending_refund_confirmation(
                user_message=user_message,
                conversation=conversation,
                pending=pending,
                auth=auth,
                discovered_map=discovered_map,
                turn_start=turn_start,
            )

        tool_observations: list[dict[str, Any]] = []
        tool_calls_summary: list[ToolCallSummary] = []
        policy_evidence_map: dict[int, ChatCitation] = {}
        fallback_citations: list[ChatCitation] = []
        executed_signatures: set[tuple[str, str]] = set()
        active_pending_summary: PendingRefundSummary | None = (
            self._to_pending_summary(pending) if pending is not None else None
        )
        pending_created_this_turn = False
        needs_final_synthesis = False

        for step in range(self.max_tool_calls + 1):
            messages = build_agent_messages(
                user_message=user_message,
                tools_description=tools_prompt,
                history=conversation.messages,
                tool_observations=tool_observations,
                pending_refund=pending,
                max_history_messages=self.max_history_messages,
            )
            t_llm = time.perf_counter()
            decision = await asyncio.to_thread(
                self.llm_client.chat_structured,
                messages,
                AgentDecision,
            )
            llm_dt = (time.perf_counter() - t_llm) * 1000.0
            llm_requests += 1
            if step == 0:
                planning_ms += llm_dt
            else:
                final_generation_ms += llm_dt

            if decision.action == "final_response":
                final_text = (decision.response or "").strip()
                if not final_text:
                    needs_final_synthesis = True
                    break

                if not tool_calls_summary:
                    logger.info(
                        "Agent returned direct final_response without tool execution (conversation=%s, step=%d).",
                        conversation.conversation_id,
                        step,
                    )
                elif policy_evidence_map:
                    logger.info(
                        "Agent generated final_response using retrieved knowledge-base context (conversation=%s, evidence_chunks=%d).",
                        conversation.conversation_id,
                        len(policy_evidence_map),
                    )

                citations = self._resolve_citations(
                    cited_sources=getattr(decision, "cited_sources", []),
                    policy_evidence_map=policy_evidence_map,
                    fallback_citations=fallback_citations,
                )
                self._record_turn(
                    conversation.conversation_id,
                    auth,
                    user_message,
                    final_text,
                    tool_calls_summary,
                )
                self._log_turn_metrics(
                    conversation_id=conversation.conversation_id,
                    total_ms=(time.perf_counter() - turn_start) * 1000.0,
                    planning_ms=planning_ms,
                    final_generation_ms=final_generation_ms,
                    llm_requests=llm_requests,
                    tool_timings=tool_timings,
                )
                return AgentResult(
                    success=True,
                    message=final_text,
                    tool_calls=tool_calls_summary,
                    citations=citations,
                    pending_refund=active_pending_summary,
                )

            if step >= self.max_tool_calls:
                limit_msg = (
                    "I reached the maximum number of tool calls allowed for a single request. "
                    "Please narrow down your request and try again."
                )
                citations = self._resolve_citations(
                    cited_sources=[],
                    policy_evidence_map=policy_evidence_map,
                    fallback_citations=fallback_citations,
                )
                self._record_turn(
                    conversation.conversation_id,
                    auth,
                    user_message,
                    limit_msg,
                    tool_calls_summary,
                )
                self._log_turn_metrics(
                    conversation_id=conversation.conversation_id,
                    total_ms=(time.perf_counter() - turn_start) * 1000.0,
                    planning_ms=planning_ms,
                    final_generation_ms=final_generation_ms,
                    llm_requests=llm_requests,
                    tool_timings=tool_timings,
                )
                return AgentResult(
                    success=False,
                    message=limit_msg,
                    tool_calls=tool_calls_summary,
                    citations=citations,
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
                citations = self._resolve_citations(
                    cited_sources=[],
                    policy_evidence_map=policy_evidence_map,
                    fallback_citations=fallback_citations,
                )
                self._record_turn(
                    conversation.conversation_id,
                    auth,
                    user_message,
                    err_msg,
                    tool_calls_summary,
                )
                self._log_turn_metrics(
                    conversation_id=conversation.conversation_id,
                    total_ms=(time.perf_counter() - turn_start) * 1000.0,
                    planning_ms=planning_ms,
                    final_generation_ms=final_generation_ms,
                    llm_requests=llm_requests,
                    tool_timings=tool_timings,
                )
                return AgentResult(
                    success=False,
                    message=err_msg,
                    tool_calls=tool_calls_summary,
                    citations=citations,
                    pending_refund=active_pending_summary,
                    error_code="INVALID_TOOL_CALL",
                )

            if tool_name == "create_refund" and pending_created_this_turn:
                logger.warning(
                    "Stopping repeated 'create_refund' call after confirmation token was issued."
                )
                needs_final_synthesis = True
                break

            signature = build_tool_signature(tool_name, validated_args)
            if signature in executed_signatures:
                logger.warning(
                    "Stopping repeated identical/equivalent tool call '%s' (args=%s).",
                    tool_name,
                    validated_args,
                )
                needs_final_synthesis = True
                break
            executed_signatures.add(signature)

            call_id = f"call_{len(tool_calls_summary) + 1}"
            t_tool = time.perf_counter()
            try:
                with agent_retrieval_only_scope(True):
                    tool_result = await self.mcp_client.call_tool(tool_name, validated_args)
            except MCPToolExecutionError as exc:
                tool_dt = (time.perf_counter() - t_tool) * 1000.0
                tool_timings.append(
                    {"tool_name": tool_name, "duration_ms": round(tool_dt, 2), "status": "error"}
                )
                logger.error(
                    "MCP tool '%s' execution raised error after %.1fms: %s",
                    tool_name,
                    tool_dt,
                    exc,
                    exc_info=True,
                )
                if not tool_observations:
                    raise
                tool_calls_summary.append(
                    ToolCallSummary(tool_name=tool_name, status="error")
                )
                tool_observations.append(
                    {
                        "tool_call_id": call_id,
                        "tool_name": tool_name,
                        "arguments": validated_args,
                        "success": False,
                        "error_code": "MCP_TOOL_EXECUTION_ERROR",
                        "data": {},
                        "message": "The tool request failed or timed out.",
                    }
                )
                needs_final_synthesis = True
                break

            tool_dt = (time.perf_counter() - t_tool) * 1000.0
            call_status = self._derive_call_status(tool_result)
            tool_timings.append(
                {"tool_name": tool_name, "duration_ms": round(tool_dt, 2), "status": call_status}
            )
            tool_calls_summary.append(
                ToolCallSummary(tool_name=tool_name, status=call_status)
            )

            obs_data = self._compact_tool_data(tool_name, tool_result.data)
            tool_observations.append(
                {
                    "tool_call_id": call_id,
                    "tool_name": tool_name,
                    "arguments": validated_args,
                    "success": tool_result.success,
                    "error_code": tool_result.error_code,
                    "data": obs_data,
                    "message": tool_result.message,
                }
            )

            if tool_name == "search_policies" and tool_result.success:
                self._collect_policy_evidence(
                    tool_result.data,
                    policy_evidence_map=policy_evidence_map,
                    fallback_citations=fallback_citations,
                )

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
                pending_created_this_turn = True

            if tool_name == "create_refund" and not tool_result.success and pending is not None:
                self.conversation_manager.set_pending_refund(
                    conversation.conversation_id,
                    auth,
                    None,
                )
                pending = None
                active_pending_summary = None

            if not tool_result.success and tool_result.error_code in _TERMINAL_FAILURE_CODES:
                denied_msg = tool_result.message or "Operation could not be completed."
                citations = self._resolve_citations(
                    cited_sources=[],
                    policy_evidence_map=policy_evidence_map,
                    fallback_citations=fallback_citations,
                )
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
                    citations=citations,
                    pending_refund=active_pending_summary,
                    error_code=tool_result.error_code,
                )

            if tool_name == "create_refund" and not tool_result.success and len(tool_observations) == 1:
                err_msg = tool_result.message or "I couldn't process this refund request."
                citations = self._resolve_citations(
                    cited_sources=[],
                    policy_evidence_map=policy_evidence_map,
                    fallback_citations=fallback_citations,
                )
                self._record_turn(
                    conversation.conversation_id,
                    auth,
                    user_message,
                    err_msg,
                    tool_calls_summary,
                )
                self._log_turn_metrics(
                    conversation_id=conversation.conversation_id,
                    total_ms=(time.perf_counter() - turn_start) * 1000.0,
                    planning_ms=planning_ms,
                    final_generation_ms=final_generation_ms,
                    llm_requests=llm_requests,
                    tool_timings=tool_timings,
                )
                return AgentResult(
                    success=False,
                    message=err_msg,
                    tool_calls=tool_calls_summary,
                    citations=citations,
                    pending_refund=active_pending_summary,
                    error_code=tool_result.error_code,
                )

            if not tool_result.success:
                # Stop tool loop on failure while preserving prior successful results for synthesis.
                needs_final_synthesis = True
                break

        # Final synthesis pass when loop exited via duplicate detection, tool failure, or empty response.
        final_text = ""
        cited_source_ids: list[int] = []
        if needs_final_synthesis or tool_observations:
            if policy_evidence_map:
                logger.info(
                    "Passing retrieved knowledge-base context to final synthesis LLM (conversation=%s, evidence_chunks=%d).",
                    conversation.conversation_id,
                    len(policy_evidence_map),
                )
            final_messages = build_final_synthesis_messages(
                user_message=user_message,
                history=conversation.messages,
                tool_observations=tool_observations,
                pending_refund=pending,
                max_history_messages=self.max_history_messages,
            )
            t_final = time.perf_counter()
            final_decision = await asyncio.to_thread(
                self.llm_client.chat_structured,
                final_messages,
                FinalAgentResponse,
            )
            final_generation_ms += (time.perf_counter() - t_final) * 1000.0
            llm_requests += 1
            final_text = (getattr(final_decision, "response", None) or "").strip()
            cited_source_ids = list(getattr(final_decision, "cited_sources", []) or [])

        citations = self._resolve_citations(
            cited_sources=cited_source_ids,
            policy_evidence_map=policy_evidence_map,
            fallback_citations=fallback_citations,
        )

        if not final_text:
            # Never silently mask generation failure as a successful HTTP 200 answer.
            self._log_turn_metrics(
                conversation_id=conversation.conversation_id,
                total_ms=(time.perf_counter() - turn_start) * 1000.0,
                planning_ms=planning_ms,
                final_generation_ms=final_generation_ms,
                llm_requests=llm_requests,
                tool_timings=tool_timings,
            )
            return AgentResult(
                success=False,
                message="Unable to generate a valid response for this request.",
                tool_calls=tool_calls_summary,
                citations=citations,
                pending_refund=active_pending_summary,
                error_code="FINAL_RESPONSE_GENERATION_FAILED",
            )

        all_tools_ok = all(tc.status != "error" for tc in tool_calls_summary)
        failed_error_code = next(
            (
                obs.get("error_code")
                for obs in reversed(tool_observations)
                if not obs.get("success", True)
            ),
            None,
        )
        self._record_turn(
            conversation.conversation_id,
            auth,
            user_message,
            final_text,
            tool_calls_summary,
        )
        self._log_turn_metrics(
            conversation_id=conversation.conversation_id,
            total_ms=(time.perf_counter() - turn_start) * 1000.0,
            planning_ms=planning_ms,
            final_generation_ms=final_generation_ms,
            llm_requests=llm_requests,
            tool_timings=tool_timings,
        )
        return AgentResult(
            success=all_tools_ok,
            message=final_text,
            tool_calls=tool_calls_summary,
            citations=citations,
            pending_refund=active_pending_summary,
            error_code=None if all_tools_ok else (failed_error_code or "TOOL_EXECUTION_FAILED"),
        )

    async def _execute_pending_refund_confirmation(
        self,
        *,
        user_message: str,
        conversation: ConversationRecord,
        pending: PendingRefundState,
        auth: AuthContext,
        discovered_map: dict[str, DiscoveredTool],
        turn_start: float,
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
            max_history_messages=self.max_history_messages,
        )
        t_llm = time.perf_counter()
        decision = await asyncio.to_thread(
            self.llm_client.chat_structured,
            messages,
            AgentDecision,
        )
        planning_ms = (time.perf_counter() - t_llm) * 1000.0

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

        t_tool = time.perf_counter()
        tool_result = await self.mcp_client.call_tool(
            "create_refund",
            {
                "payment_id": str(pending.payment_id),
                "confirmation_token": pending.confirmation_token,
            },
        )
        tool_dt = (time.perf_counter() - t_tool) * 1000.0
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
            self._log_turn_metrics(
                conversation_id=conversation.conversation_id,
                total_ms=(time.perf_counter() - turn_start) * 1000.0,
                planning_ms=planning_ms,
                final_generation_ms=0.0,
                llm_requests=1,
                tool_timings=[{"tool_name": "create_refund", "duration_ms": round(tool_dt, 2), "status": call_status}],
            )
            return AgentResult(
                success=True,
                message=msg,
                tool_calls=summary,
            )

        # Clear stale or definitively rejected tokens; preserve on transient backend error.
        if tool_result.error_code in {
            "CONFIRMATION_TOKEN_EXPIRED",
            "INVALID_CONFIRMATION_TOKEN",
            "CONFIRMATION_TOKEN_ALREADY_USED",
            "INSUFFICIENT_REFUNDABLE_AMOUNT",
            "INSUFFICIENT_BALANCE",
            "INVALID_PAYMENT_STATE",
            "PAYMENT_NOT_FOUND",
            "IDEMPOTENCY_CONFLICT",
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
        self._log_turn_metrics(
            conversation_id=conversation.conversation_id,
            total_ms=(time.perf_counter() - turn_start) * 1000.0,
            planning_ms=planning_ms,
            final_generation_ms=0.0,
            llm_requests=1,
            tool_timings=[{"tool_name": "create_refund", "duration_ms": round(tool_dt, 2), "status": call_status}],
        )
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
    def _compact_tool_data(tool_name: str, data: dict[str, Any]) -> dict[str, Any]:
        """Trim redundant or internal metadata fields from tool observations sent to the LLM."""
        if tool_name == "create_refund":
            hidden_fields = {"confirmation_token", "expires_at", "idempotency_key"}
            return {k: v for k, v in data.items() if k not in hidden_fields}
        if tool_name != "search_policies":
            return data
        compact = {
            "success": data.get("success", True),
            "has_evidence": data.get("has_evidence", False),
            "query": data.get("query", ""),
        }
        if data.get("answer"):
            compact["answer"] = data["answer"]
        if data.get("results"):
            compact["results"] = [
                {
                    "source_reference": item.get("source_reference"),
                    "citation": item.get("citation"),
                    "source": item.get("source"),
                    "page": item.get("page_number") or item.get("page"),
                    "text": item.get("text"),
                }
                for item in data["results"]
                if isinstance(item, dict)
            ]
        elif data.get("sources"):
            compact["sources"] = data["sources"]
        if data.get("message"):
            compact["message"] = data["message"]
        if data.get("error_code"):
            compact["error_code"] = data["error_code"]
        return compact

    @staticmethod
    def _collect_policy_evidence(
        data: dict[str, Any],
        *,
        policy_evidence_map: dict[int, ChatCitation],
        fallback_citations: list[ChatCitation],
    ) -> None:
        """Collect deduplicated candidate evidence citations from `search_policies` output."""
        existing_keys = {
            (c.source, c.page_number, c.chunk_id)
            for c in list(policy_evidence_map.values()) + fallback_citations
        }
        for raw in data.get("results", []):
            if isinstance(raw, dict) and "source" in raw and "chunk_id" in raw:
                ref = int(raw.get("source_reference") or (len(policy_evidence_map) + 1))
                cit = ChatCitation(
                    source=str(raw["source"]),
                    page_number=raw.get("page_number") or raw.get("page"),
                    chunk_id=str(raw["chunk_id"]),
                    source_reference=ref,
                )
                key = (cit.source, cit.page_number, cit.chunk_id)
                if ref not in policy_evidence_map and key not in existing_keys:
                    policy_evidence_map[ref] = cit
                    existing_keys.add(key)

        for raw in data.get("sources", []):
            if isinstance(raw, dict) and "source" in raw and "chunk_id" in raw:
                cit = ChatCitation(
                    source=str(raw["source"]),
                    page_number=raw.get("page_number"),
                    chunk_id=str(raw["chunk_id"]),
                    source_reference=int(raw.get("source_reference", 1)),
                )
                if not any(
                    (c.source, c.page_number, c.chunk_id)
                    == (cit.source, cit.page_number, cit.chunk_id)
                    for c in fallback_citations
                ):
                    fallback_citations.append(cit)

    @staticmethod
    def _resolve_citations(
        *,
        cited_sources: list[Any],
        policy_evidence_map: dict[int, ChatCitation],
        fallback_citations: list[ChatCitation],
    ) -> list[ChatCitation]:
        """Validate LLM-cited source IDs against retrieved evidence while preserving deduplicated citations."""
        if policy_evidence_map:
            if cited_sources:
                validated: list[ChatCitation] = []
                seen_refs: set[int] = set()
                seen_chunks: set[tuple[str, int | None, str]] = set()
                for raw_ref in cited_sources:
                    ref_id = CitationHandler._parse_ref_id(raw_ref)
                    if ref_id is None or ref_id in seen_refs:
                        continue
                    cit = policy_evidence_map.get(ref_id)
                    if cit is None:
                        continue
                    dedup_key = (cit.source, cit.page_number, cit.chunk_id)
                    if dedup_key in seen_chunks:
                        continue
                    seen_refs.add(ref_id)
                    seen_chunks.add(dedup_key)
                    validated.append(cit)
                return validated
            # If evidence chunks were used in retrieval_only mode without explicit cited_sources,
            # fall back to pre-validated citations if present (e.g. full_rag), else empty list.
            return list(fallback_citations) if len(fallback_citations) < len(policy_evidence_map) else []
        return list(fallback_citations)

    @staticmethod
    def _log_turn_metrics(
        *,
        conversation_id: UUID,
        total_ms: float,
        planning_ms: float,
        final_generation_ms: float,
        llm_requests: int,
        tool_timings: list[dict[str, Any]],
    ) -> None:
        logger.info(
            "Agent turn metrics: conversation=%s total_ms=%.1f planning_ms=%.1f "
            "final_gen_ms=%.1f llm_requests=%d mcp_calls=%d tools=%s",
            conversation_id,
            total_ms,
            planning_ms,
            final_generation_ms,
            llm_requests,
            len(tool_timings),
            tool_timings,
        )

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
