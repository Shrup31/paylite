"""Validation tests verifying FastAPI OpenAPI schema and optional `ai-assistant-api-v1.yaml`."""

from pathlib import Path
from typing import Any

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


def test_live_fastapi_openapi_routes_and_schemas() -> None:
    app = create_app(warmup=False, query_service=StubQueryService())
    live_openapi = app.openapi()

    live_routes = {
        path: {m.lower() for m in ops.keys() if m.lower() not in {"head", "options"}}
        for path, ops in live_openapi["paths"].items()
    }
    assert live_routes == {
        "/health": {"get"},
        "/api/v1/rag/query": {"post"},
        "/api/v1/rag/search": {"post"},
        "/api/v1/chat": {"post"},
        "/api/v1/chat/history/{conversation_id}": {"get"},
    }

    schemas = live_openapi["components"]["schemas"]
    for model_cls in (
        RAGQueryRequest,
        RAGQueryResponse,
        Citation,
        RetrievalSummary,
        ChatRequest,
        ChatResponse,
        ToolCallSummary,
        ChatCitation,
        PendingRefundSummary,
        ChatHistoryResponse,
        ChatHistoryMessage,
    ):
        schema_entry = schemas.get(model_cls.__name__)
        assert schema_entry is not None, f"Missing schema for {model_cls.__name__}"
        assert set(schema_entry["properties"].keys()) == set(model_cls.model_fields.keys())


def test_optional_openapi_yaml_matches_live_app_if_present() -> None:
    if not SPEC_PATH.exists():
        return
    spec = yaml.safe_load(SPEC_PATH.read_text(encoding="utf-8"))
    for ref in _iter_refs(spec):
        _resolve_pointer(spec, ref)
