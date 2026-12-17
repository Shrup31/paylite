"""Modular Ollama HTTP client reusable across RAG and future PayLite features."""

import json
import logging
import re
import time
from typing import Any, Sequence, TypeVar

import httpx
from pydantic import BaseModel, ValidationError

logger = logging.getLogger(__name__)

T = TypeVar("T", bound=BaseModel)

_THINK_BLOCK_RE = re.compile(r"<think>.*?</think>", flags=re.DOTALL | re.IGNORECASE)
_CODE_FENCE_RE = re.compile(r"^```(?:json)?\s*(.*?)\s*```$", flags=re.DOTALL | re.IGNORECASE)


class LLMError(Exception):
    """Base exception for LLM client failures."""


class LLMConnectionError(LLMError):
    """Raised when the Ollama service is unreachable."""


class LLMModelNotFoundError(LLMError):
    """Raised when the configured Ollama model is not installed."""


class LLMTimeoutError(LLMError):
    """Raised when an Ollama request exceeds the configured timeout."""


class LLMResponseError(LLMError):
    """Raised when Ollama returns an empty, malformed, or invalid response."""


class OllamaClient:
    """HTTP client for communicating with a local Ollama model instance."""

    def __init__(
        self,
        base_url: str = "http://localhost:11434",
        model: str = "qwen3:4b",
        timeout: float = 120.0,
        http_client: httpx.Client | None = None,
        num_ctx: int | None = 4096,
        keep_alive: str | None = "10m",
    ) -> None:
        if timeout <= 0:
            raise ValueError(f"timeout must be positive, got {timeout}.")
        self.base_url = base_url.rstrip("/")
        self.model = model
        self.timeout = timeout
        self.num_ctx = num_ctx
        self.keep_alive = keep_alive
        self._owns_client = http_client is None
        self._client = http_client or httpx.Client(
            base_url=self.base_url,
            timeout=httpx.Timeout(self.timeout),
            limits=httpx.Limits(max_connections=20, max_keepalive_connections=10),
        )

    def close(self) -> None:
        """Close the underlying HTTP client if owned by this instance."""
        if self._owns_client:
            self._client.close()

    def health_check(self, verify_model: bool = True) -> bool:
        """Check whether Ollama is reachable and optionally whether `self.model` exists."""
        try:
            response = self._client.get("/api/tags", timeout=min(self.timeout, 10.0))
        except httpx.ConnectTimeout as exc:
            raise LLMConnectionError(
                f"Ollama service is unavailable at '{self.base_url}': {exc}"
            ) from exc
        except httpx.TimeoutException as exc:
            raise LLMTimeoutError(f"Ollama health check timed out: {exc}") from exc
        except httpx.RequestError as exc:
            raise LLMConnectionError(
                f"Ollama service is unavailable at '{self.base_url}': {exc}"
            ) from exc

        if response.status_code != 200:
            raise LLMResponseError(
                f"Ollama health check returned HTTP {response.status_code}."
            )

        if not verify_model:
            return True

        try:
            payload = response.json()
        except ValueError as exc:
            raise LLMResponseError("Invalid JSON returned by Ollama /api/tags.") from exc

        models = [m.get("name", "") for m in payload.get("models", []) if isinstance(m, dict)]
        if not self._model_matches(self.model, models):
            raise LLMModelNotFoundError(
                f"Configured Ollama model '{self.model}' is not installed."
            )
        return True

    def chat(
        self,
        messages: Sequence[dict[str, Any]],
        *,
        response_format: dict[str, Any] | str | None = None,
        temperature: float = 0.0,
        think: bool | None = False,
        num_predict: int | None = None,
    ) -> str:
        """Send a chat completion request to Ollama and return the raw content string."""
        options: dict[str, Any] = {"temperature": temperature}
        if self.num_ctx is not None:
            options["num_ctx"] = self.num_ctx
        if num_predict is not None:
            options["num_predict"] = num_predict

        request_body: dict[str, Any] = {
            "model": self.model,
            "messages": list(messages),
            "stream": False,
            "options": options,
        }
        if self.keep_alive is not None:
            request_body["keep_alive"] = self.keep_alive
        if response_format is not None:
            request_body["format"] = response_format
        if think is not None:
            request_body["think"] = think

        start = time.perf_counter()
        try:
            response = self._client.post("/api/chat", json=request_body)
        except httpx.ConnectTimeout as exc:
            raise LLMConnectionError(
                f"Unable to connect to Ollama at '{self.base_url}': {exc}"
            ) from exc
        except httpx.TimeoutException as exc:
            raise LLMTimeoutError(
                f"Ollama request timed out after {self.timeout}s."
            ) from exc
        except httpx.RequestError as exc:
            raise LLMConnectionError(
                f"Unable to connect to Ollama at '{self.base_url}': {exc}"
            ) from exc

        if response.status_code == 404:
            raise LLMModelNotFoundError(
                f"Ollama model '{self.model}' was not found (HTTP 404)."
            )

        if response.status_code >= 400:
            detail = self._extract_error_message(response)
            if "not found" in detail.lower() and "model" in detail.lower():
                raise LLMModelNotFoundError(
                    f"Ollama model '{self.model}' is unavailable: {detail}"
                )
            raise LLMResponseError(
                f"Ollama returned HTTP {response.status_code}: {detail}"
            )

        try:
            data = response.json()
        except ValueError as exc:
            raise LLMResponseError("Ollama returned invalid JSON response.") from exc

        if isinstance(data, dict) and data.get("error"):
            err_msg = str(data["error"])
            if "not found" in err_msg.lower():
                raise LLMModelNotFoundError(err_msg)
            raise LLMResponseError(f"Ollama generation error: {err_msg}")

        message = data.get("message") if isinstance(data, dict) else None
        raw_content = message.get("content") if isinstance(message, dict) else None
        if not isinstance(raw_content, str):
            raise LLMResponseError("Ollama response missing 'message.content'.")

        cleaned = _THINK_BLOCK_RE.sub("", raw_content).strip()
        if not cleaned:
            raise LLMResponseError("Ollama returned an empty response.")
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.debug(
            "Ollama chat completed in %.1fms (model=%s, messages=%d, response_chars=%d).",
            elapsed_ms,
            self.model,
            len(messages),
            len(cleaned),
        )
        return cleaned

    def chat_structured(
        self,
        messages: Sequence[dict[str, Any]],
        schema_model: type[T],
        *,
        temperature: float = 0.0,
        think: bool | None = False,
        num_predict: int | None = None,
    ) -> T:
        """Request structured JSON output from Ollama and validate against `schema_model`."""
        chat_kwargs: dict[str, Any] = {
            "response_format": schema_model.model_json_schema(),
            "temperature": temperature,
            "think": think,
        }
        if num_predict is not None:
            chat_kwargs["num_predict"] = num_predict
        raw_text = self.chat(messages, **chat_kwargs)
        json_text = self._unwrap_json_text(raw_text)

        try:
            parsed = json.loads(json_text)
        except json.JSONDecodeError as exc:
            raise LLMResponseError(
                f"Failed to parse structured JSON from Ollama output: {exc}"
            ) from exc

        if not isinstance(parsed, dict):
            raise LLMResponseError("Structured Ollama response must be a JSON object.")

        try:
            return schema_model.model_validate(parsed)
        except ValidationError as exc:
            raise LLMResponseError(
                f"Structured Ollama response failed schema validation: {exc}"
            ) from exc

    @staticmethod
    def _unwrap_json_text(text: str) -> str:
        """Strip optional markdown code fences surrounding JSON output."""
        stripped = text.strip()
        fence_match = _CODE_FENCE_RE.match(stripped)
        if fence_match:
            return fence_match.group(1).strip()
        return stripped

    @staticmethod
    def _extract_error_message(response: httpx.Response) -> str:
        """Extract a clean error message from an Ollama error HTTP response."""
        try:
            payload = response.json()
            if isinstance(payload, dict) and "error" in payload:
                return str(payload["error"])
        except ValueError:
            pass
        return response.text.strip() or "Unknown Ollama error"

    @staticmethod
    def _model_matches(target: str, installed_models: list[str]) -> bool:
        """Check if `target` matches an installed Ollama model tag."""
        if target in installed_models:
            return True
        if ":" not in target:
            return any(name == target or name.startswith(f"{target}:") for name in installed_models)
        return False
