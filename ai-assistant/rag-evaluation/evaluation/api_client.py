"""HTTP client for querying PayLite AI Assistant's POST /api/v1/rag/query endpoint."""

from __future__ import annotations

from dataclasses import dataclass, field
import logging
import time
from typing import Any

import requests

from config.settings import EvaluationSettings

logger = logging.getLogger(__name__)

VALID_QUERY_STATUSES = {"SUCCESS", "INSUFFICIENT_CONTEXT"}


class RAGApiError(Exception):
    """Base error raised for PayLite RAG API communication or contract failures."""

    def __init__(self, message: str, *, question_id: str | None = None) -> None:
        self.question_id = question_id
        self.reason = message
        prefix = f"[{question_id}] " if question_id else ""
        super().__init__(f"{prefix}{message}")


class RAGConnectionError(RAGApiError):
    """Raised when the FastAPI server cannot be reached or times out."""


class RAGHttpError(RAGApiError):
    """Raised when the FastAPI server returns a non-2xx HTTP status code."""

    def __init__(
        self,
        message: str,
        *,
        status_code: int,
        response_body: str = "",
        question_id: str | None = None,
    ) -> None:
        self.status_code = status_code
        self.response_body = response_body
        super().__init__(message, question_id=question_id)


class RAGResponseParseError(RAGApiError):
    """Raised when the API response violates the expected RAGQueryResponse schema."""


@dataclass(frozen=True)
class RAGQueryApiResult:
    """Validated answer, retrieved contexts, and metadata returned by /api/v1/rag/query."""

    question_id: str
    question: str
    answer: str
    retrieved_contexts: list[str]
    status: str
    citations: list[dict[str, Any]] = field(default_factory=list)
    retrieval: dict[str, Any] = field(default_factory=dict)
    timings_ms: dict[str, float] = field(default_factory=dict)
    raw_results: list[dict[str, Any]] = field(default_factory=list)


def parse_rag_response(
    payload: Any,
    *,
    question_id: str = "UNKNOWN",
    fallback_question: str = "",
) -> RAGQueryApiResult:
    """Strictly parse and validate a `RAGQueryResponse` JSON payload."""
    if not isinstance(payload, dict):
        raise RAGResponseParseError(
            f"Expected JSON object response, got {type(payload).__name__}.",
            question_id=question_id,
        )

    missing_keys = [key for key in ("status", "answer", "results") if key not in payload]
    if missing_keys:
        raise RAGResponseParseError(
            f"Response missing required field(s): {', '.join(missing_keys)}.",
            question_id=question_id,
        )

    status_value = payload["status"]
    if not isinstance(status_value, str) or status_value not in VALID_QUERY_STATUSES:
        raise RAGResponseParseError(
            f"Unexpected response status '{status_value}'; expected one of {sorted(VALID_QUERY_STATUSES)}.",
            question_id=question_id,
        )

    answer_value = payload["answer"]
    if not isinstance(answer_value, str) or not answer_value.strip():
        raise RAGResponseParseError(
            "Response field 'answer' must be a non-empty string.",
            question_id=question_id,
        )

    raw_results = payload["results"]
    if not isinstance(raw_results, list):
        raise RAGResponseParseError(
            f"Response field 'results' must be a list, got {type(raw_results).__name__}.",
            question_id=question_id,
        )

    retrieved_contexts: list[str] = []
    validated_results: list[dict[str, Any]] = []
    for idx, item in enumerate(raw_results):
        if not isinstance(item, dict):
            raise RAGResponseParseError(
                f"Element {idx} of 'results' must be an object, got {type(item).__name__}.",
                question_id=question_id,
            )
        if "text" not in item:
            raise RAGResponseParseError(
                f"Element {idx} of 'results' is missing required field 'text'.",
                question_id=question_id,
            )
        chunk_text = item["text"]
        if not isinstance(chunk_text, str) or not chunk_text.strip():
            raise RAGResponseParseError(
                f"Element {idx} of 'results' has empty or non-string 'text'.",
                question_id=question_id,
            )
        # Preserve exact retrieved text without truncation or reformatting.
        retrieved_contexts.append(chunk_text)
        validated_results.append(item)

    if status_value == "SUCCESS" and not retrieved_contexts:
        raise RAGResponseParseError(
            "Endpoint returned status='SUCCESS' with zero retrieved contexts in 'results'.",
            question_id=question_id,
        )

    if status_value == "INSUFFICIENT_CONTEXT":
        logger.warning(
            "Question %s returned INSUFFICIENT_CONTEXT (%d retrieved contexts).",
            question_id,
            len(retrieved_contexts),
        )

    question_value = payload.get("question")
    if not isinstance(question_value, str) or not question_value.strip():
        question_value = fallback_question

    citations = payload.get("citations")
    if citations is None:
        citations = []
    elif not isinstance(citations, list):
        raise RAGResponseParseError(
            f"Response field 'citations' must be a list, got {type(citations).__name__}.",
            question_id=question_id,
        )

    retrieval = payload.get("retrieval")
    if retrieval is None:
        retrieval = {}
    elif not isinstance(retrieval, dict):
        raise RAGResponseParseError(
            f"Response field 'retrieval' must be an object, got {type(retrieval).__name__}.",
            question_id=question_id,
        )

    timings_ms = payload.get("timings_ms")
    if timings_ms is None:
        timings_ms = {}
    elif not isinstance(timings_ms, dict):
        raise RAGResponseParseError(
            f"Response field 'timings_ms' must be an object, got {type(timings_ms).__name__}.",
            question_id=question_id,
        )

    return RAGQueryApiResult(
        question_id=question_id,
        question=question_value,
        answer=answer_value.strip(),
        retrieved_contexts=retrieved_contexts,
        status=status_value,
        citations=citations,
        retrieval=retrieval,
        timings_ms=timings_ms,
        raw_results=validated_results,
    )


class PayLiteRAGClient:
    """Synchronous HTTP client for PayLite's `POST /api/v1/rag/query` endpoint."""

    def __init__(self, settings: EvaluationSettings, session: requests.Session | None = None) -> None:
        self.settings = settings
        self._owns_session = session is None
        self._session = session or requests.Session()

    def close(self) -> None:
        """Close the underlying `requests.Session` if owned by this client."""
        if self._owns_session:
            self._session.close()

    def __enter__(self) -> "PayLiteRAGClient":
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    def check_health(self) -> dict[str, Any]:
        """Verify that the PayLite FastAPI server is reachable and healthy."""
        health_url = self.settings.rag_health_url
        try:
            response = self._session.get(
                health_url,
                timeout=min(self.settings.api_timeout, 10.0),
            )
        except requests.RequestException as exc:
            raise RAGConnectionError(
                f"Failed to connect to PayLite FastAPI server at '{health_url}': {exc}"
            ) from exc

        if response.status_code != 200:
            raise RAGHttpError(
                f"Health endpoint '{health_url}' returned HTTP {response.status_code}.",
                status_code=response.status_code,
                response_body=response.text[:500],
            )

        try:
            body = response.json()
        except ValueError as exc:
            raise RAGResponseParseError(
                f"Health endpoint '{health_url}' returned invalid JSON: {exc}"
            ) from exc

        if not isinstance(body, dict) or body.get("status") != "ok":
            raise RAGResponseParseError(
                f"Unexpected health response payload from '{health_url}': {body}"
            )
        return body

    def query(self, question: str, *, question_id: str = "UNKNOWN") -> RAGQueryApiResult:
        """Send a single question to `POST /api/v1/rag/query` and validate the response."""
        if not isinstance(question, str) or not question.strip():
            raise ValueError(f"[{question_id}] Question must be a non-empty string.")

        payload = {"question": question.strip()}
        url = self.settings.rag_query_url
        max_attempts = self.settings.max_retries + 1

        logger.info("Processing %s: %s", question_id, payload["question"])

        last_exc: RAGApiError | None = None
        for attempt in range(max_attempts):
            try:
                response = self._session.post(
                    url,
                    json=payload,
                    headers={"Content-Type": "application/json", "Accept": "application/json"},
                    timeout=self.settings.api_timeout,
                )
            except (requests.ConnectionError, requests.Timeout, requests.ChunkedEncodingError) as exc:
                last_exc = RAGConnectionError(
                    f"Network error calling '{url}': {exc}",
                    question_id=question_id,
                )
                if attempt < max_attempts - 1:
                    delay = self.settings.retry_backoff_seconds * (2 ** attempt)
                    logger.warning(
                        "%s transient connection error (attempt %d/%d): %s. Retrying in %.1fs...",
                        question_id,
                        attempt + 1,
                        max_attempts,
                        exc,
                        delay,
                    )
                    time.sleep(delay)
                    continue
                raise last_exc from exc
            except requests.RequestException as exc:
                raise RAGConnectionError(
                    f"Request failed calling '{url}': {exc}",
                    question_id=question_id,
                ) from exc

            # Never retry 4xx client/validation errors automatically.
            if 400 <= response.status_code < 500:
                raise RAGHttpError(
                    f"Endpoint '{url}' returned HTTP {response.status_code}: {response.text[:300]}",
                    status_code=response.status_code,
                    response_body=response.text,
                    question_id=question_id,
                )

            if response.status_code >= 500:
                last_exc = RAGHttpError(
                    f"Endpoint '{url}' returned server error HTTP {response.status_code}: {response.text[:300]}",
                    status_code=response.status_code,
                    response_body=response.text,
                    question_id=question_id,
                )
                if attempt < max_attempts - 1:
                    delay = self.settings.retry_backoff_seconds * (2 ** attempt)
                    logger.warning(
                        "%s server error HTTP %d (attempt %d/%d). Retrying in %.1fs...",
                        question_id,
                        response.status_code,
                        attempt + 1,
                        max_attempts,
                        delay,
                    )
                    time.sleep(delay)
                    continue
                raise last_exc

            if response.status_code != 200:
                raise RAGHttpError(
                    f"Endpoint '{url}' returned unexpected HTTP {response.status_code}.",
                    status_code=response.status_code,
                    response_body=response.text,
                    question_id=question_id,
                )

            try:
                raw_json = response.json()
            except ValueError as exc:
                raise RAGResponseParseError(
                    f"Endpoint returned invalid JSON: {exc}",
                    question_id=question_id,
                ) from exc

            result = parse_rag_response(
                raw_json,
                question_id=question_id,
                fallback_question=payload["question"],
            )
            logger.info(
                "Completed %s: status=%s, retrieved_contexts=%d, answer_chars=%d",
                question_id,
                result.status,
                len(result.retrieved_contexts),
                len(result.answer),
            )
            return result

        assert last_exc is not None
        raise last_exc
