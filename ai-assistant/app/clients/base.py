"""Shared utilities, merchant context, locking, and JSON store helpers for clients."""

from collections.abc import Iterator
from contextlib import contextmanager
from contextvars import ContextVar
from datetime import datetime, timezone
import json
import logging
import math
import os
from pathlib import Path
import re
import threading
import time
from typing import Any, TypeVar
from uuid import UUID, uuid4

import httpx
from pydantic import BaseModel, Field

from app.clients.exceptions import (
    DownstreamBadResponseError,
    DownstreamServiceUnavailableError,
    DownstreamTimeoutError,
    IdempotencyConflictError,
    InsufficientBalanceError,
    InsufficientRefundableAmountError,
    InvalidClientRequestError,
    InvalidPaymentStateError,
    MerchantAccessDeniedError,
    MockDataError,
    PayLiteClientError,
)

T = TypeVar("T")

_FILE_LOCKS_GUARD = threading.Lock()
_FILE_LOCKS: dict[Path, threading.RLock] = {}
_CORRELATION_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_REQUEST_CORRELATION_ID: ContextVar[str | None] = ContextVar(
    "paylite_request_correlation_id",
    default=None,
)
logger = logging.getLogger(__name__)


class MerchantContext(BaseModel):
    """Authenticated caller context derived from verified Module 1 JWT claims."""

    user_id: UUID = Field(..., alias="userId")
    merchant_id: UUID | None = Field(default=None, alias="merchantId")
    role: str
    permissions: list[str] = Field(default_factory=list)
    access_token: str | None = Field(default=None, exclude=True, repr=False)

    model_config = {"populate_by_name": True}


MerchantIdentity = UUID | str | MerchantContext


def get_file_lock(file_path: Path) -> threading.RLock:
    """Return a re-entrant lock bound to the resolved mock JSON file path."""
    resolved = file_path.resolve()
    with _FILE_LOCKS_GUARD:
        lock = _FILE_LOCKS.get(resolved)
        if lock is None:
            lock = threading.RLock()
            _FILE_LOCKS[resolved] = lock
        return lock


def normalize_correlation_id(correlation_id: str | None) -> str:
    """Preserve a safe correlation ID matching PayLite's filter rules or generate a UUID4."""
    if isinstance(correlation_id, str):
        candidate = correlation_id.strip()
        if candidate and _CORRELATION_ID_RE.match(candidate):
            return candidate
    return str(uuid4())


def get_request_correlation_id() -> str | None:
    """Return the active request-scoped correlation ID, if bound."""
    return _REQUEST_CORRELATION_ID.get()


@contextmanager
def correlation_id_scope(correlation_id: str | None = None) -> Iterator[str]:
    """Bind a validated or generated correlation ID to the active request scope."""
    resolved = normalize_correlation_id(correlation_id)
    token = _REQUEST_CORRELATION_ID.set(resolved)
    try:
        yield resolved
    finally:
        _REQUEST_CORRELATION_ID.reset(token)


def resolve_correlation_id(correlation_id: str | None) -> str:
    """Resolve correlation ID from explicit argument, active request scope, or new UUID4."""
    if isinstance(correlation_id, str) and correlation_id.strip():
        return normalize_correlation_id(correlation_id)
    scoped = _REQUEST_CORRELATION_ID.get()
    if scoped:
        return scoped
    return str(uuid4())


def get_downstream_access_token(merchant: "MerchantIdentity | None" = None) -> str | None:
    """Resolve the original request-scoped Bearer token without global storage or logging."""
    if isinstance(merchant, MerchantContext) and merchant.access_token:
        return merchant.access_token
    from app.auth.auth_context import get_request_access_token

    return get_request_access_token()


def build_downstream_auth_headers(
    merchant: "MerchantIdentity | None" = None,
    *,
    correlation_id: str | None = None,
) -> dict[str, str]:
    """Build downstream HTTP headers forwarding the original request-scoped access JWT."""
    corr_id = resolve_correlation_id(correlation_id)
    token = get_downstream_access_token(merchant)
    if not token:
        raise PayLiteClientError(
            "Request-scoped access token is required for downstream REST calls.",
            code="AUTHENTICATION_REQUIRED",
            status_code=401,
            title="Authentication Required",
            correlation_id=corr_id,
        )
    return {
        "Authorization": f"Bearer {token}",
        "X-Correlation-Id": corr_id,
        "Accept": "application/json",
    }


def _extract_problem_fields(response: httpx.Response) -> tuple[str, str]:
    """Extract `(code, detail)` safely from a downstream RFC 7807 JSON response."""
    try:
        payload = response.json()
    except ValueError:
        return "", ""
    if not isinstance(payload, dict):
        return "", ""
    code = str(payload.get("code") or payload.get("error_code") or "").strip()
    detail = str(payload.get("detail") or payload.get("message") or payload.get("title") or "").strip()
    return code, detail


def _request_downstream_raw_json(
    *,
    http_client: httpx.Client | None,
    base_url: str,
    timeout: float | httpx.Timeout,
    method: str,
    path: str,
    headers: dict[str, str],
    params: dict[str, Any] | None = None,
    content: str | bytes | None = None,
    correlation_id: str,
    downstream_service: str = "downstream",
    not_found_error_factory: Any = None,
) -> Any:
    """Execute a synchronous downstream REST request and parse normalized JSON."""
    url = f"{base_url.rstrip('/')}{path}"
    start = time.perf_counter()
    try:
        if http_client is not None:
            response = http_client.request(
                method,
                url,
                headers=headers,
                params=params,
                content=content,
                timeout=timeout,
            )
        else:
            with httpx.Client(timeout=timeout) as client:
                response = client.request(
                    method,
                    url,
                    headers=headers,
                    params=params,
                    content=content,
                )
    except httpx.TimeoutException as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] Downstream REST timeout service=%s method=%s path=%s error=%s duration_ms=%.1f",
            correlation_id,
            downstream_service,
            method,
            path,
            type(exc).__name__,
            elapsed_ms,
        )
        raise DownstreamTimeoutError(correlation_id=correlation_id) from exc
    except httpx.RequestError as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] Downstream REST error service=%s method=%s path=%s error=%s duration_ms=%.1f",
            correlation_id,
            downstream_service,
            method,
            path,
            type(exc).__name__,
            elapsed_ms,
        )
        raise DownstreamServiceUnavailableError(correlation_id=correlation_id) from exc

    elapsed_ms = (time.perf_counter() - start) * 1000.0
    logger.info(
        "[%s] Downstream REST call service=%s method=%s path=%s status=%d duration_ms=%.1f",
        correlation_id,
        downstream_service,
        method,
        path,
        response.status_code,
        elapsed_ms,
    )

    if 200 <= response.status_code < 300:
        try:
            return response.json()
        except ValueError as exc:
            raise DownstreamBadResponseError(correlation_id=correlation_id) from exc

    code, detail = _extract_problem_fields(response)
    status_code = response.status_code

    if status_code >= 500:
        raise DownstreamServiceUnavailableError(correlation_id=correlation_id)
    if status_code == 401:
        raise PayLiteClientError(
            detail or "Downstream authentication failed.",
            code=code or "INVALID_TOKEN",
            status_code=401,
            title="Unauthorized",
            correlation_id=correlation_id,
        )
    if status_code == 403:
        raise MerchantAccessDeniedError(
            detail or "Access denied by downstream PayLite service.",
            correlation_id=correlation_id,
        )
    if status_code == 404:
        if not_found_error_factory is not None:
            raise not_found_error_factory(detail, correlation_id)
        raise PayLiteClientError(
            detail or "Requested resource was not found.",
            code=code or "NOT_FOUND",
            status_code=404,
            title="Not Found",
            correlation_id=correlation_id,
        )
    if status_code == 409:
        upper_code = code.upper()
        if "IDEMPOTENCY" in upper_code:
            raise IdempotencyConflictError(
                detail or "Idempotency key conflict.",
                correlation_id=correlation_id,
            )
        if "INSUFFICIENT" in upper_code or "REFUND_LIMIT" in upper_code or "AMOUNT" in upper_code:
            raise InsufficientRefundableAmountError(
                detail or "Requested refund exceeds remaining refundable amount.",
                correlation_id=correlation_id,
            )
        raise InvalidPaymentStateError(
            detail or "Operation conflicts with current resource state.",
            correlation_id=correlation_id,
        )
    if status_code == 422:
        if "INSUFFICIENT" in code.upper() or "BALANCE" in code.upper():
            raise InsufficientBalanceError(
                detail or "Merchant balance is insufficient for the requested refund.",
                correlation_id=correlation_id,
            )
        raise InvalidClientRequestError(
            detail or "Unprocessable downstream request.",
            correlation_id=correlation_id,
        )
    if status_code == 400:
        raise InvalidClientRequestError(
            detail or "Invalid downstream request parameters.",
            correlation_id=correlation_id,
        )
    raise DownstreamBadResponseError(correlation_id=correlation_id)


def request_downstream_json(
    *,
    http_client: httpx.Client | None,
    base_url: str,
    timeout: float | httpx.Timeout,
    method: str,
    path: str,
    headers: dict[str, str],
    params: dict[str, Any] | None = None,
    content: str | bytes | None = None,
    correlation_id: str,
    downstream_service: str = "downstream",
    not_found_error_factory: Any = None,
) -> dict[str, Any]:
    """Execute a synchronous downstream REST request requiring a JSON object response."""
    data = _request_downstream_raw_json(
        http_client=http_client,
        base_url=base_url,
        timeout=timeout,
        method=method,
        path=path,
        headers=headers,
        params=params,
        content=content,
        correlation_id=correlation_id,
        downstream_service=downstream_service,
        not_found_error_factory=not_found_error_factory,
    )
    if not isinstance(data, dict):
        raise DownstreamBadResponseError(correlation_id=correlation_id)
    return data


def request_downstream_json_payload(
    *,
    http_client: httpx.Client | None,
    base_url: str,
    timeout: float | httpx.Timeout,
    method: str,
    path: str,
    headers: dict[str, str],
    params: dict[str, Any] | None = None,
    content: str | bytes | None = None,
    correlation_id: str,
    downstream_service: str = "downstream",
    not_found_error_factory: Any = None,
) -> dict[str, Any] | list[Any]:
    """Execute a synchronous downstream REST request accepting either a JSON object or array."""
    data = _request_downstream_raw_json(
        http_client=http_client,
        base_url=base_url,
        timeout=timeout,
        method=method,
        path=path,
        headers=headers,
        params=params,
        content=content,
        correlation_id=correlation_id,
        downstream_service=downstream_service,
        not_found_error_factory=not_found_error_factory,
    )
    if not isinstance(data, (dict, list)):
        raise DownstreamBadResponseError(correlation_id=correlation_id)
    return data


def resolve_uuid(value: UUID | str, field_name: str, correlation_id: str | None = None) -> UUID:
    """Parse and validate a UUID argument."""
    if isinstance(value, UUID):
        return value
    if isinstance(value, str) and value.strip():
        try:
            return UUID(value.strip())
        except ValueError as exc:
            raise InvalidClientRequestError(
                f"Invalid UUID format for '{field_name}'.",
                correlation_id=correlation_id,
            ) from exc
    raise InvalidClientRequestError(
        f"'{field_name}' must be a valid UUID.",
        correlation_id=correlation_id,
    )


def resolve_merchant_id(
    merchant: MerchantIdentity,
    correlation_id: str | None = None,
) -> UUID:
    """Extract and validate a merchant UUID from a raw ID or `MerchantContext`."""
    if isinstance(merchant, MerchantContext):
        if merchant.merchant_id is None:
            raise MerchantAccessDeniedError(
                "Authenticated context does not have an authorized merchant scope.",
                correlation_id=correlation_id,
            )
        return merchant.merchant_id
    return resolve_uuid(merchant, "merchant_id", correlation_id=correlation_id)


def utc_now_iso() -> str:
    """Return the current UTC timestamp formatted as ISO-8601 ending in `Z`."""
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


def validate_pagination(
    limit: int,
    page: int,
    *,
    max_limit: int = 100,
    correlation_id: str | None = None,
) -> None:
    """Validate pagination parameters (`page >= 1`, `1 <= limit <= max_limit`)."""
    if page < 1:
        raise InvalidClientRequestError(
            f"page must be >= 1, got {page}.",
            correlation_id=correlation_id,
        )
    if limit < 1 or limit > max_limit:
        raise InvalidClientRequestError(
            f"limit must be between 1 and {max_limit}, got {limit}.",
            correlation_id=correlation_id,
        )


def paginate_items(items: list[T], page: int, limit: int) -> tuple[list[T], int, int]:
    """Slice sorted items for `(page, limit)` and return `(page_items, total_items, total_pages)`."""
    total_items = len(items)
    total_pages = math.ceil(total_items / limit) if total_items > 0 else 0
    start = (page - 1) * limit
    end = start + limit
    return items[start:end], total_items, total_pages


def read_json_file(file_path: Path, correlation_id: str | None = None) -> dict[str, Any]:
    """Read and parse a mock JSON dataset file safely."""
    if not file_path.exists():
        raise MockDataError(
            f"Mock data file not found: '{file_path}'.",
            correlation_id=correlation_id,
        )
    try:
        content = file_path.read_text(encoding="utf-8")
        data = json.loads(content)
    except (OSError, ValueError) as exc:
        raise MockDataError(
            f"Failed to load mock data from '{file_path}': {exc}",
            correlation_id=correlation_id,
        ) from exc

    if not isinstance(data, dict):
        raise MockDataError(
            f"Mock data file '{file_path}' must contain a top-level JSON object.",
            correlation_id=correlation_id,
        )
    return data


def write_json_file_atomic(
    file_path: Path,
    payload: dict[str, Any],
    correlation_id: str | None = None,
) -> None:
    """Atomically write updated mock JSON data using a temporary file replacement."""
    tmp_path = file_path.with_suffix(f"{file_path.suffix}.tmp.{os.getpid()}.{threading.get_ident()}")
    try:
        tmp_path.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
        os.replace(tmp_path, file_path)
    except OSError as exc:
        if tmp_path.exists():
            try:
                tmp_path.unlink()
            except OSError:
                pass
        raise MockDataError(
            f"Failed to persist mock data to '{file_path}': {exc}",
            correlation_id=correlation_id,
        ) from exc
