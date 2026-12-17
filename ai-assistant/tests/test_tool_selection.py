"""Unit tests for ToolSelector prompt formatting and schema validation."""

import pytest

from app.agent.tool_selector import (
    AgentDecision,
    ToolSelector,
    ToolValidationError,
    build_tool_signature,
)
from app.mcp.client import DiscoveredTool


@pytest.fixture()
def discovered_tools() -> dict[str, DiscoveredTool]:
    return {
        "search_policies": DiscoveredTool(
            name="search_policies",
            description="Search policy documents.",
            input_schema={
                "type": "object",
                "properties": {"query": {"type": "string"}},
                "required": ["query"],
            },
        ),
        "get_payment_status": DiscoveredTool(
            name="get_payment_status",
            description="Get payment status by payment_id.",
            input_schema={
                "type": "object",
                "properties": {"payment_id": {"type": "string"}},
                "required": ["payment_id"],
            },
        ),
        "list_recent_payments": DiscoveredTool(
            name="list_recent_payments",
            description="List recent payments.",
            input_schema={
                "type": "object",
                "properties": {
                    "limit": {"type": "integer"},
                    "offset": {"type": "integer"},
                    "status": {"type": ["string", "null"]},
                },
            },
        ),
        "get_balance": DiscoveredTool(
            name="get_balance",
            description="Get wallet balance.",
            input_schema={
                "type": "object",
                "properties": {"currency": {"type": "string"}},
            },
        ),
        "create_refund": DiscoveredTool(
            name="create_refund",
            description="Create or confirm a refund.",
            input_schema={
                "type": "object",
                "properties": {
                    "payment_id": {"type": "string"},
                    "amount": {"type": ["string", "number", "null"]},
                    "confirmation_token": {"type": ["string", "null"]},
                },
                "required": ["payment_id"],
            },
        ),
    }


def test_tool_selector_validates_known_tools_and_strips_forbidden_args(
    discovered_tools: dict[str, DiscoveredTool],
) -> None:
    prompt_text = ToolSelector.format_tools_for_prompt(list(discovered_tools.values()))
    assert "search_policies" in prompt_text
    assert "create_refund" in prompt_text

    decision = AgentDecision(
        action="tool_call",
        tool_name="create_refund",
        arguments={
            "payment_id": "a1000000-0000-4000-8000-000000000001",
            "amount": "500.00",
            "merchant_id": "22222222-2222-4222-8222-222222222222",
            "confirmed": True,
            "confirmation_token": "spoofed_token",
        },
    )
    name, clean_args = ToolSelector.validate_decision(decision, discovered_tools)
    assert name == "create_refund"
    assert clean_args == {
        "payment_id": "a1000000-0000-4000-8000-000000000001",
        "amount": "500.00",
    }


def test_tool_selector_rejects_unknown_tools_and_invalid_arguments(
    discovered_tools: dict[str, DiscoveredTool],
) -> None:
    with pytest.raises(ToolValidationError):
        ToolSelector.validate_decision(
            AgentDecision(action="tool_call", tool_name="drop_table", arguments={}),
            discovered_tools,
        )

    with pytest.raises(ToolValidationError):
        ToolSelector.validate_decision(
            AgentDecision(action="tool_call", tool_name="get_payment_status", arguments={}),
            discovered_tools,
        )

    with pytest.raises(ToolValidationError):
        ToolSelector.validate_decision(
            AgentDecision(
                action="tool_call",
                tool_name="list_recent_payments",
                arguments={"limit": "not-an-integer"},
            ),
            discovered_tools,
        )


def test_build_tool_signature_normalizes_equivalents_and_preserves_distinct_queries() -> None:
    sig1 = build_tool_signature("search_policies", {"query": "settlement charges"})
    sig2 = build_tool_signature("search_policies", {"query": "  Settlement   Charges? "})
    sig3 = build_tool_signature("search_policies", {"query": "what is settlement charges?"})
    sig_diff = build_tool_signature("search_policies", {"query": "refund policy"})

    assert sig1 == sig2 == sig3
    assert sig1 != sig_diff

    assert build_tool_signature("get_balance", {}) == build_tool_signature(
        "get_balance", {"currency": "inr"}
    )
    assert build_tool_signature("get_balance", {"currency": "INR"}) != build_tool_signature(
        "get_balance", {"currency": "USD"}
    )
    assert build_tool_signature(
        "create_refund", {"payment_id": "abc", "amount": 100}
    ) == build_tool_signature(
        "create_refund", {"payment_id": "ABC", "amount": "100.00", "reason": None}
    )
