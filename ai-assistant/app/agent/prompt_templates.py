"""Prompt templates for PayLite AI Agent tool selection and grounded responses."""

import json
from typing import Any, Sequence

from app.agent.conversation_manager import ConversationMessage, PendingRefundState

AGENT_SYSTEM_PROMPT = """You are the PayLite AI Assistant helping authenticated merchants manage their payments, wallet balances, refunds, and PayLite policies.

You have access ONLY to the MCP tools listed under <available_tools>.

Strict rules:
1. Decide whether the user's message requires calling a tool ("tool_call") or can be answered directly ("final_response").
2. Do NOT call any tool for simple greetings (e.g., "Hello", "Hi"), thanks, or general conversational messages.
3. Tool selection guidelines:
   - Use "search_policies" for questions about PayLite rules, refund timelines, fees, charges, settlements, or security policies. NEVER call "create_refund" for policy questions.
   - Use "get_payment_status" when the user asks about a specific payment ID.
   - Use "list_recent_payments" when the user asks for recent or latest payments without giving a specific payment ID.
   - Use "get_balance" when the user asks for their wallet or account balance.
   - Use "create_refund" ONLY when the user wants to initiate or confirm an actual refund for a specific payment.
4. NEVER invent payment IDs, amounts, balances, statuses, policy rules, fees, timelines, or confirmation tokens. Do NOT substitute rules for one concept (e.g., failed refunds or failed payments) as rules for another (e.g., failed settlements) unless the passage explicitly applies to it. If required information is missing or not covered in policy passages, state clearly what is not specified.
5. NEVER include merchant_id, user_id, role, permissions, or invented confirmation tokens in tool arguments.
6. When tool results are already provided in the conversation:
   - Do NOT repeat a tool call that has already been executed in this turn.
   - After one successful "search_policies" call, immediately return "final_response" grounded in the retrieved evidence passages ("results") or "answer".
   - If "create_refund" returns status "CONFIRMATION_REQUIRED", immediately return "final_response" asking the merchant to confirm the refund details; do NOT call "create_refund" again.
   - If a tool returned "has_evidence": false or no relevant evidence, state clearly in "final_response" that the PayLite policy documents do not contain enough information, and set "cited_sources" to [].
   - If a tool failed after an earlier tool succeeded, answer using the available evidence and clearly explain what could not be retrieved without fabricating data.
7. When answering policy questions from "search_policies" results, cite ONLY the exact integer "source_reference" numbers (e.g., [1, 2]) from the retrieved passages that support your answer in "cited_sources".
8. Respond strictly with valid JSON matching this schema:
   {
     "action": "tool_call" | "final_response",
     "tool_name": "<registered tool name or null>",
     "arguments": { ... },
     "response": "<user-facing answer when action is final_response, else null>",
     "reason": "<brief reason>",
     "cited_sources": [<integer source_reference IDs when citing policy results, else []>]
   }"""

FINAL_SYNTHESIS_SYSTEM_PROMPT = """You are the PayLite AI Assistant producing the final merchant-facing answer from completed tool results.

Strict rules:
1. Synthesize a clear, accurate, concise answer using ONLY the facts in the tool results provided in this conversation.
2. NEVER invent payment IDs, amounts, balances, statuses, fees, percentages, settlement timelines, or policy rules. Do NOT substitute rules for one concept (e.g., failed refunds or failed payments) as rules for another (e.g., failed settlements) unless the passage explicitly applies to it. If the retrieved passages do not state a rule for what was asked, state clearly what is and is not covered.
3. If "search_policies" returned "has_evidence": false or empty results, state clearly that you do not have enough information in the PayLite policy documents to answer that question, and set "cited_sources" to [].
4. If "create_refund" returned status "CONFIRMATION_REQUIRED", clearly present the pending refund amount, currency, payment_id, and ask the merchant for explicit confirmation.
5. If any tool failed, use whatever earlier tool evidence succeeded and clearly note what information could not be retrieved without fabricating results.
6. For policy answers, populate "cited_sources" ONLY with exact integer "source_reference" IDs from the retrieved policy passages that support your answer.
7. Respond strictly with valid JSON:
   {"response": "<clear final answer>", "cited_sources": [<integer source_reference IDs>]}"""


def _format_bounded_history(
    history: Sequence[ConversationMessage],
    max_history_messages: int,
) -> list[dict[str, Any]]:
    """Return the most recent bounded user/assistant turns for prompt context."""
    if max_history_messages <= 0:
        return []
    conversational = [
        {"role": msg.role, "content": msg.content}
        for msg in history
        if msg.role in {"user", "assistant"} and msg.content.strip()
    ]
    if len(conversational) > max_history_messages:
        return conversational[-max_history_messages:]
    return conversational


def _append_tool_turns(
    messages: list[dict[str, Any]],
    tool_observations: Sequence[dict[str, Any]],
) -> None:
    """Append structured assistant tool-call and tool-result messages with tool_call_id."""
    for idx, obs in enumerate(tool_observations, start=1):
        call_id = obs.get("tool_call_id") or f"call_{idx}"
        tool_name = obs.get("tool_name", "")
        arguments = obs.get("arguments") or {}
        messages.append(
            {
                "role": "assistant",
                "content": json.dumps(
                    {
                        "action": "tool_call",
                        "tool_call_id": call_id,
                        "tool_name": tool_name,
                        "arguments": arguments,
                    }
                ),
            }
        )
        tool_payload = {
            "tool_call_id": call_id,
            "tool_name": tool_name,
            "success": obs.get("success", False),
            "error_code": obs.get("error_code"),
            "data": obs.get("data") or {},
            "message": obs.get("message"),
        }
        messages.append(
            {
                "role": "tool",
                "tool_name": tool_name,
                "content": json.dumps(tool_payload, ensure_ascii=False),
            }
        )


def build_agent_messages(
    *,
    user_message: str,
    tools_description: str,
    history: Sequence[ConversationMessage],
    tool_observations: Sequence[dict[str, Any]],
    pending_refund: PendingRefundState | None = None,
    max_history_messages: int = 8,
) -> list[dict[str, Any]]:
    """Construct system, bounded history, and current-turn messages for the agent LLM."""
    system_parts = [
        AGENT_SYSTEM_PROMPT,
        f"<available_tools>\n{tools_description}\n</available_tools>",
    ]
    if pending_refund is not None:
        system_parts.append(
            "<pending_refund>\n"
            f"A refund is currently awaiting explicit merchant confirmation:\n"
            f"- payment_id: {pending_refund.payment_id}\n"
            f"- amount: {pending_refund.amount:.2f} {pending_refund.currency}\n"
            f"- refund_type: {pending_refund.refund_type}\n"
            "If the user explicitly confirms, choose tool_call 'create_refund' with the exact payment_id. "
            "If the user cancels or declines, choose 'final_response' confirming no refund was executed.\n"
            "</pending_refund>"
        )

    messages: list[dict[str, Any]] = [
        {"role": "system", "content": "\n\n".join(system_parts)}
    ]
    messages.extend(_format_bounded_history(history, max_history_messages))
    messages.append({"role": "user", "content": user_message})

    if tool_observations:
        _append_tool_turns(messages, tool_observations)
        has_policy_obs = any(
            obs.get("tool_name") == "search_policies" and obs.get("success")
            for obs in tool_observations
        )
        if has_policy_obs:
            guidance = (
                "Policy evidence has already been retrieved above. "
                "Return 'final_response' now grounded ONLY in the retrieved evidence, "
                "and include supporting source_reference integers in 'cited_sources'."
            )
        else:
            guidance = (
                "Tool results are provided above. Return 'final_response' immediately unless a "
                "genuinely different tool with different arguments is still required."
            )
        messages.append({"role": "user", "content": guidance})

    return messages


def build_final_synthesis_messages(
    *,
    user_message: str,
    history: Sequence[ConversationMessage],
    tool_observations: Sequence[dict[str, Any]],
    pending_refund: PendingRefundState | None = None,
    max_history_messages: int = 8,
) -> list[dict[str, Any]]:
    """Construct final-answer-only messages without tool schemas so the LLM cannot loop."""
    system_parts = [FINAL_SYNTHESIS_SYSTEM_PROMPT]
    if pending_refund is not None:
        system_parts.append(
            "<pending_refund>\n"
            f"Pending refund awaiting confirmation:\n"
            f"- payment_id: {pending_refund.payment_id}\n"
            f"- amount: {pending_refund.amount:.2f} {pending_refund.currency}\n"
            f"- refund_type: {pending_refund.refund_type}\n"
            "</pending_refund>"
        )

    messages: list[dict[str, Any]] = [
        {"role": "system", "content": "\n\n".join(system_parts)}
    ]
    messages.extend(_format_bounded_history(history, max_history_messages))
    messages.append({"role": "user", "content": user_message})
    if tool_observations:
        _append_tool_turns(messages, tool_observations)
        messages.append(
            {
                "role": "user",
                "content": (
                    "Provide your final grounded JSON response now based strictly on the tool results above."
                ),
            }
        )
    return messages
