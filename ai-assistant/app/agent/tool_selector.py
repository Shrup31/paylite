"""Structured tool-call schema validation against discovered MCP tool definitions."""

from decimal import Decimal, InvalidOperation
import json
import re
from typing import Any, Literal, Mapping, Sequence

import jsonschema
from pydantic import BaseModel, Field

from app.mcp.client import DiscoveredTool
from app.schemas.payment import quantize_money

_FORBIDDEN_LLM_ARGS = frozenset(
    {"merchant_id", "user_id", "role", "permissions", "confirmed", "confirmation_token"}
)
_SPACE_RE = re.compile(r"\s+")
_PUNCT_TRIM_RE = re.compile(r"^[\s\W_]+|[\s\W_]+$")
_LEADING_QUERY_PREFIX_RE = re.compile(
    r"^(?:what\s+is|what\s+are|when\s+is|when\s+are|where\s+is|how\s+do|how\s+does|how\s+long|"
    r"tell\s+me\s+about|explain|can\s+you\s+tell\s+me\s+about)\s+(?:the\s+|a\s+|an\s+)?",
    flags=re.IGNORECASE,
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
    cited_sources: list[int] = Field(default_factory=list)


class FinalAgentResponse(BaseModel):
    """Structured final answer schema that disallows requesting further tools."""

    response: str
    cited_sources: list[int] = Field(default_factory=list)


def normalize_search_query(query: str) -> str:
    """Normalize a policy search query for duplicate detection while keeping distinct topics separate."""
    collapsed = _SPACE_RE.sub(" ", query).strip().lower()
    stripped = _LEADING_QUERY_PREFIX_RE.sub("", collapsed).strip()
    cleaned = _PUNCT_TRIM_RE.sub("", stripped)
    return _SPACE_RE.sub(" ", cleaned).strip() or collapsed


def normalize_tool_arguments(tool_name: str, arguments: Mapping[str, Any]) -> dict[str, Any]:
    """Canonicalize validated tool arguments for accurate per-request duplicate detection."""
    normalized: dict[str, Any] = {}
    for key, value in arguments.items():
        if value is None:
            continue
        if isinstance(value, str):
            val = _SPACE_RE.sub(" ", value).strip()
            if not val:
                continue
            if tool_name == "search_policies" and key == "query":
                normalized[key] = normalize_search_query(val)
            elif tool_name == "create_refund" and key == "amount":
                try:
                    normalized[key] = f"{quantize_money(val):.2f}"
                except (TypeError, ValueError, InvalidOperation):
                    normalized[key] = val.lower()
            elif key in {"currency", "status"}:
                normalized[key] = val.upper()
            else:
                normalized[key] = val.lower()
        elif tool_name == "create_refund" and key == "amount" and isinstance(value, (int, float, Decimal)):
            try:
                normalized[key] = f"{quantize_money(str(value)):.2f}"
            except (TypeError, ValueError, InvalidOperation):
                normalized[key] = value
        else:
            normalized[key] = value

    if tool_name == "get_balance" and "currency" not in normalized:
        normalized["currency"] = "INR"
    if tool_name == "list_recent_payments":
        normalized.setdefault("limit", 10)
        normalized.setdefault("offset", 0)

    return normalized


def build_tool_signature(tool_name: str, arguments: Mapping[str, Any]) -> tuple[str, str]:
    """Build a canonical `(tool_name, canonical_json_args)` signature for duplicate detection."""
    canonical = normalize_tool_arguments(tool_name, arguments)
    return tool_name, json.dumps(canonical, sort_keys=True)


class ToolSelector:
    """Formats discovered MCP tools for the LLM and validates LLM tool calls."""

    @staticmethod
    def format_tools_for_prompt(tools: Sequence[DiscoveredTool]) -> str:
        """Render discovered MCP tool names, descriptions, and compact schemas for prompting."""
        if not tools:
            return "No MCP tools are currently available."

        blocks: list[str] = []
        for tool in tools:
            compact_schema = {
                k: v for k, v in (tool.input_schema or {}).items() if k != "title"
            }
            if isinstance(compact_schema.get("properties"), dict):
                compact_schema["properties"] = {
                    pname: {
                        pk: pv
                        for pk, pv in pval.items()
                        if pk != "title"
                    }
                    if isinstance(pval, dict)
                    else pval
                    for pname, pval in compact_schema["properties"].items()
                }
            schema_str = json.dumps(compact_schema, separators=(",", ":"))
            blocks.append(
                f"Tool: {tool.name}\n"
                f"Description: {tool.description}\n"
                f"Schema: {schema_str}"
            )
        return "\n---\n".join(blocks)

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
