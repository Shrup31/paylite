"""Validation tests comparing `api-spec/ai-assistant-api-v1.yaml` to FastAPI routes and schemas."""

from pathlib import Path
from typing import Any

from fastapi.routing import APIRoute
import yaml

from app.main import create_app
from app.rag.schemas.query import Citation, RAGQueryRequest, RAGQueryResponse, RetrievalSummary
from app.schemas.chat import (
    ChatCitation,
    ChatHistoryMessage,
    ChatHistoryResponse,
    ChatRequest,
    ChatResponse,
    PendingRefundSummary,
    ToolCallSummary,
)
from tests.mcp_helpers import StubQueryService

SPEC_PATH = Path(__file__).resolve().parents[2] / "api-spec" / "ai-assistant-api-v1.yaml"


def _iter_refs(node: Any) -> list[str]:
    refs: list[str] = []
    if isinstance(node, dict):
        for key, value in node.items():
            if key == "$ref" and isinstance(value, str):
                refs.append(value)
            else:
                refs.extend(_iter_refs(value))
    elif isinstance(node, list):
        for item in node:
            refs.extend(_iter_refs(item))
    return refs


def _resolve_pointer(doc: dict[str, Any], ref: str) -> Any:
    assert ref.startswith("#/"), f"Unexpected non-local $ref: {ref}"
    current: Any = doc
    for part in ref[2:].split("/"):
        assert isinstance(current, dict) and part in current, f"Unresolved $ref segment '{part}' in {ref}"
        current = current[part]
    return current


def test_openapi_yaml_is_valid_and_all_internal_refs_resolve() -> None:
    assert SPEC_PATH.exists(), f"Missing OpenAPI spec at {SPEC_PATH}"
    spec = yaml.safe_load(SPEC_PATH.read_text(encoding="utf-8"))
    assert isinstance(spec, dict)
    assert spec["openapi"].startswith("3.0")
    assert spec["info"]["title"] == "PayLite AI Assistant API"
    assert "bearerAuth" in spec["components"]["securitySchemes"]

    refs = _iter_refs(spec)
    assert refs
    for ref in refs:
        _resolve_pointer(spec, ref)


def test_openapi_paths_and_schemas_match_live_fastapi_app(tmp_path: Path) -> None:
    spec = yaml.safe_load(SPEC_PATH.read_text(encoding="utf-8"))
    app = create_app(warmup=False, query_service=StubQueryService())
    live_openapi = app.openapi()

    live_routes = {
        path: {m.lower() for m in ops.keys() if m.lower() not in {"head", "options"}}
        for path, ops in live_openapi["paths"].items()
    }

    spec_routes = {
        path: {m.lower() for m in ops.keys()}
        for path, ops in spec["paths"].items()
    }
    assert spec_routes == live_routes

    # Protected endpoints must declare bearerAuth security; public routes must declare security: []
    assert spec["paths"]["/health"]["get"]["security"] == []
    assert spec["paths"]["/api/v1/rag/query"]["post"]["security"] == []
    assert spec["paths"]["/api/v1/chat"]["post"]["security"] == [{"bearerAuth": []}]
    assert spec["paths"]["/api/v1/chat/history/{conversation_id}"]["get"]["security"] == [
        {"bearerAuth": []}
    ]

    # Validate documented component schemas match Pydantic model fields exactly
    schemas = spec["components"]["schemas"]
    model_mapping = {
        "RAGQueryRequest": RAGQueryRequest,
        "RAGQueryResponse": RAGQueryResponse,
        "Citation": Citation,
        "RetrievalSummary": RetrievalSummary,
        "ChatRequest": ChatRequest,
        "ChatResponse": ChatResponse,
        "ToolCallSummary": ToolCallSummary,
        "ChatCitation": ChatCitation,
        "PendingRefundSummary": PendingRefundSummary,
        "ChatHistoryResponse": ChatHistoryResponse,
        "ChatHistoryMessage": ChatHistoryMessage,
    }
    for schema_name, model_cls in model_mapping.items():
        spec_props = set(schemas[schema_name]["properties"].keys())
        model_fields = set(model_cls.model_fields.keys())
        assert spec_props == model_fields, f"Schema mismatch for {schema_name}"
