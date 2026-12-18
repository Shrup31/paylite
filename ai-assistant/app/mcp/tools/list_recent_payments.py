"""MCP tool: list_recent_payments — lists merchant-scoped payments via PaymentClient."""

import logging
import time

from app.auth.authorization import authorize_tool_execution
from app.clients.base import resolve_correlation_id
from app.clients.exceptions import PayLiteClientError
from app.mcp.dependencies import MCPDependencies
from app.mcp.errors import InvalidToolInputError, MCPToolError, sanitize_client_error
from app.mcp.schemas import ListRecentPaymentsResponse, PaymentSummaryItem
from app.schemas.payment import PaymentRecord

logger = logging.getLogger(__name__)

_MAX_LIMIT = 100


def _to_summary_item(record: PaymentRecord) -> PaymentSummaryItem:
    return PaymentSummaryItem(
        payment_id=str(record.payment_id),
        status=record.status.value,
        amount=f"{record.amount:.2f}",
        currency=record.currency,
        payment_method=record.payment_method,
        merchant_reference=record.merchant_reference,
        decline_code=record.decline_code,
        masked_card=f"****{record.card_last_four}" if record.card_last_four else None,
        created_at=record.created_at.isoformat(),
    )


def execute_list_recent_payments(
    *,
    limit: int = 10,
    offset: int = 0,
    status: str | None = None,
    deps: MCPDependencies,
) -> ListRecentPaymentsResponse:
    """Execute the `list_recent_payments` tool delegating pagination/filtering to `PaymentClient`."""
    corr_id = resolve_correlation_id(None)
    start = time.perf_counter()

    try:
        auth = deps.auth_provider.get_current_auth_context()
        authorize_tool_execution(auth, "list_recent_payments")

        if limit < 1 or limit > _MAX_LIMIT:
            raise InvalidToolInputError(
                f"limit must be between 1 and {_MAX_LIMIT}, got {limit}."
            )
        if offset < 0:
            raise InvalidToolInputError(f"offset must be >= 0, got {offset}.")

        merchant_ctx = auth.to_merchant_context()
        first_page = (offset // limit) + 1
        last_page = ((offset + limit - 1) // limit) + 1
        start_in_first_page = offset % limit

        collected: list[PaymentRecord] = []
        total_items = 0
        for page_num in range(first_page, last_page + 1):
            page_result = deps.payment_client.list_recent_payments(
                merchant_ctx,
                limit=limit,
                page=page_num,
                status=status,
                correlation_id=corr_id,
            )
            total_items = page_result.total_items
            collected.extend(page_result.items)

        sliced = collected[start_in_first_page : start_in_first_page + limit]
        items = [_to_summary_item(p) for p in sliced]
        msg = (
            f"Returned {len(items)} payment(s) out of {total_items} total."
            if items
            else "No payments found matching the requested criteria."
        )

        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.info(
            "[%s] MCP tool list_recent_payments completed in %.1fms (returned=%d, total=%d).",
            corr_id,
            elapsed_ms,
            len(items),
            total_items,
        )
        return ListRecentPaymentsResponse(
            success=True,
            payments=items,
            total=total_items,
            limit=limit,
            offset=offset,
            message=msg,
        )
    except MCPToolError as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool list_recent_payments error in %.1fms (%s).",
            corr_id,
            elapsed_ms,
            exc.error_code,
        )
        return ListRecentPaymentsResponse(
            success=False,
            limit=limit,
            offset=offset,
            error_code=exc.error_code,
            message=exc.message,
        )
    except PayLiteClientError as exc:
        code, safe_msg = sanitize_client_error(exc)
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool list_recent_payments client error in %.1fms (%s).",
            corr_id,
            elapsed_ms,
            code,
        )
        return ListRecentPaymentsResponse(
            success=False,
            limit=limit,
            offset=offset,
            error_code=code,
            message=safe_msg,
        )
    except Exception as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.error(
            "[%s] Unexpected error in list_recent_payments after %.1fms: %s",
            corr_id,
            elapsed_ms,
            type(exc).__name__,
        )
        return ListRecentPaymentsResponse(
            success=False,
            limit=limit,
            offset=offset,
            error_code="INTERNAL_ERROR",
            message="Unable to list recent payments at this time.",
        )
