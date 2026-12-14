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
   - Use "search_policies" for questions about PayLite rules, refund timelines, fees, charges, or security policies. NEVER call "create_refund" for policy questions.
   - Use "get_payment_status" when the user asks about a specific payment ID.
   - Use "list_recent_payments" when the user asks for recent or latest payments without giving a specific payment ID.
   - Use "get_balance" when the user asks for their wallet or account balance.
   - Use "create_refund" ONLY when the user wants to initiate or confirm an actual refund for a specific payment.
4. NEVER invent payment IDs, amounts, balances, statuses, policy rules, or confirmation tokens. If required information (such as a payment_id) is missing, use "final_response" to ask the user clearly.
5. NEVER include merchant_id, user_id, role, permissions, or invented confirmation tokens in tool arguments.
6. Ground every factual claim in the actual tool outputs under <tool_results>. Preserve policy source citations when answering policy questions.
7. If a tool fails, clearly communicate that the information could not be retrieved without fabricating results.
8. Respond strictly with valid JSON matching this schema:
   {
     "action": "tool_call" | "final_response",
     "tool_name": "<registered tool name or null>",
     "arguments": { ... },
     "response": "<user-facing answer when action is final_response, else null>",
     "reason": "<brief reason>"
   }"""


def build_agent_messages(
    *,
    user_message: str,
    tools_description: str,
    history: Sequence[ConversationMessage],
    tool_observations: Sequence[dict[str, Any]],
    pending_refund: PendingRefundState | None = None,
) -> list[dict[str, str]]:
    """Construct system, history, and current-turn messages for the agent LLM."""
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

    messages: list[dict[str, str]] = [
        {"role": "system", "content": "\n\n".join(system_parts)}
    ]

    for msg in history:
        if msg.role in {"user", "assistant"}:
            messages.append({"role": msg.role, "content": msg.content})

    user_content = user_message
    if tool_observations:
        obs_json = json.dumps(list(tool_observations), indent=2)
        user_content = (
            f"User message: {user_message}\n\n"
            f"<tool_results>\n{obs_json}\n</tool_results>\n\n"
            "Using the tool results above, either invoke another tool if genuinely needed or return 'final_response'."
        )

    messages.append({"role": "user", "content": user_content})
    return messages
