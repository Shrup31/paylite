"""Shared utilities, merchant context, locking, and JSON store helpers for clients."""

from datetime import datetime, timezone
import json
import math
import os
from pathlib import Path
import threading
from typing import Any, TypeVar
from uuid import UUID, uuid4

from pydantic import BaseModel, Field

from app.clients.exceptions import InvalidClientRequestError, MockDataError

T = TypeVar("T")

_FILE_LOCKS_GUARD = threading.Lock()
_FILE_LOCKS: dict[Path, threading.RLock] = {}


class MerchantContext(BaseModel):
    """Authenticated caller context derived from verified Module 1 JWT claims."""

    user_id: UUID = Field(..., alias="userId")
    merchant_id: UUID | None = Field(default=None, alias="merchantId")
    role: str
    permissions: list[str] = Field(default_factory=list)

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


def resolve_correlation_id(correlation_id: str | None) -> str:
    """Preserve caller correlation ID or generate a fresh UUID4 string."""
    if correlation_id and correlation_id.strip():
        return correlation_id.strip()
    return str(uuid4())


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
            raise InvalidClientRequestError(
                "Authenticated context does not contain a merchantId claim.",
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
