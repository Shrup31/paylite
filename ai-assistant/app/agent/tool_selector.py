"""Structured tool-call schema validation against discovered MCP tool definitions."""

import json
from typing import Any, Literal, Mapping, Sequence

import jsonschema
from pydantic import BaseModel, Field

from app.mcp.client import DiscoveredTool

_FORBIDDEN_LLM_ARGS = frozenset(
    {"merchant_id", "user_id", "role", "permissions", "confirmed", "confirmation_token"}
)


class ToolValidationError(ValueError):
    """Raised when an LLM-selected tool name or argument payload fails validation."""


class AgentDecision(BaseModel):
    """Structured JSON decision returned by the LLM at each agent loop step."""

    action: Literal["tool_call", "final_response"]
    tool_name: str | None = None
    arguments: dict[str, Any] = Field(default_factory=dict)
    response: str | None = None
    reason: str | None = None


class ToolSelector:
    """Formats discovered MCP tools for the LLM and validates LLM tool calls."""

    @staticmethod
    def format_tools_for_prompt(tools: Sequence[DiscoveredTool]) -> str:
        """Render discovered MCP tool names, descriptions, and schemas for prompting."""
        if not tools:
            return "No MCP tools are currently available."

        blocks: list[str] = []
        for tool in tools:
            schema_str = json.dumps(tool.input_schema, indent=2)
            blocks.append(
                f"Tool: {tool.name}\n"
                f"Description: {tool.description}\n"
                f"Input JSON Schema:\n{schema_str}"
            )
        return "\n\n---\n\n".join(blocks)

    @staticmethod
    def validate_decision(
        decision: AgentDecision,
        discovered_tools: Mapping[str, DiscoveredTool],
    ) -> tuple[str, dict[str, Any]]:
        """Validate `tool_name` and `arguments` against `discovered_tools` schemas."""
        if decision.action != "tool_call":
            raise ToolValidationError("Decision action is not 'tool_call'.")

        if not decision.tool_name or not decision.tool_name.strip():
            raise ToolValidationError("LLM selected 'tool_call' without specifying 'tool_name'.")

        tool_name = decision.tool_name.strip()
        tool_def = discovered_tools.get(tool_name)
        if tool_def is None:
            raise ToolValidationError(
                f"Tool '{tool_name}' is not in the discovered MCP tool list."
            )

        if not isinstance(decision.arguments, dict):
            raise ToolValidationError("Tool arguments must be a JSON object.")

        # Security: strip any LLM-supplied identity, permission, or forged confirmation fields.
        sanitized_args: dict[str, Any] = {
            key: value
            for key, value in decision.arguments.items()
            if key not in _FORBIDDEN_LLM_ARGS
        }

        schema = tool_def.input_schema or {}
        schema_props = schema.get("properties")
        if isinstance(schema_props, dict):
            sanitized_args = {
                key: value for key, value in sanitized_args.items() if key in schema_props
            }

        try:
            jsonschema.validate(instance=sanitized_args, schema=schema)
        except jsonschema.ValidationError as exc:
            raise ToolValidationError(
                f"Invalid arguments for tool '{tool_name}': {exc.message}"
            ) from exc

        return tool_name, sanitized_args
