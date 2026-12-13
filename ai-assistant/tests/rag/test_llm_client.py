"""Tests for the modular Ollama HTTP client."""

import json

import httpx
import pytest

from app.llm.llm_client import (
    LLMConnectionError,
    LLMModelNotFoundError,
    LLMResponseError,
    LLMTimeoutError,
    OllamaClient,
)
from app.rag.schemas.query import LLMGeneratedAnswer


def _mock_client(handler) -> httpx.Client:
    return httpx.Client(
        base_url="http://localhost:11434",
        transport=httpx.MockTransport(handler),
    )


def test_ollama_structured_chat_success() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/api/chat"
        payload = json.loads(request.content)
        assert payload["model"] == "qwen3:4b"
        assert payload["stream"] is False
        return httpx.Response(
            200,
            json={
                "message": {
                    "role": "assistant",
                    "content": json.dumps(
                        {
                            "answer": "Standard processing fee is 1.5% plus taxes.",
                            "cited_sources": [1],
                        }
                    ),
                }
            },
        )

    client = OllamaClient(http_client=_mock_client(handler))
    result = client.chat_structured(
        [{"role": "user", "content": "What is the fee?"}],
        LLMGeneratedAnswer,
    )
    assert result.answer == "Standard processing fee is 1.5% plus taxes."
    assert result.cited_sources == [1]


def test_ollama_connection_and_timeout_errors() -> None:
    def conn_error(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("Connection refused", request=request)

    with pytest.raises(LLMConnectionError):
        OllamaClient(http_client=_mock_client(conn_error)).chat(
            [{"role": "user", "content": "hi"}]
        )

    def timeout_error(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("Timed out", request=request)

    with pytest.raises(LLMTimeoutError):
        OllamaClient(http_client=_mock_client(timeout_error)).chat(
            [{"role": "user", "content": "hi"}]
        )


def test_ollama_model_missing_empty_and_invalid_structured_responses() -> None:
    def missing_model(request: httpx.Request) -> httpx.Response:
        return httpx.Response(404, json={"error": "model 'qwen3:4b' not found"})

    with pytest.raises(LLMModelNotFoundError):
        OllamaClient(http_client=_mock_client(missing_model)).chat(
            [{"role": "user", "content": "hi"}]
        )

    def empty_resp(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"message": {"role": "assistant", "content": "   "}})

    with pytest.raises(LLMResponseError):
        OllamaClient(http_client=_mock_client(empty_resp)).chat(
            [{"role": "user", "content": "hi"}]
        )

    def malformed_json(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={"message": {"role": "assistant", "content": "not-json-at-all"}},
        )

    with pytest.raises(LLMResponseError):
        OllamaClient(http_client=_mock_client(malformed_json)).chat_structured(
            [{"role": "user", "content": "hi"}],
            LLMGeneratedAnswer,
        )
