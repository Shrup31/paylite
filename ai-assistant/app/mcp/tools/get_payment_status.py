"""MCP tool: get_payment_status — fetches merchant-scoped payment status via PaymentClient."""

import logging
import time

from app.auth.authorization import authorize_tool_execution
from app.clients.base import resolve_correlation_id
from app.clients.exceptions import PayLiteClientError
from app.mcp.dependencies import MCPDependencies
from app.mcp.errors import MCPToolError, sanitize_client_error
from app.mcp.schemas import PaymentStatusToolResponse

logger = logging.getLogger(__name__)


def _mask_last_four(last_four: str | None) -> str | None:
    return f"****{last_four}" if last_four else None


def execute_get_payment_status(
    payment_id: str,
    deps: MCPDependencies,
) -> PaymentStatusToolResponse:
    """Execute the `get_payment_status` tool using the shared `PaymentClient`."""
    corr_id = resolve_correlation_id(None)
    start = time.perf_counter()

    try:
        auth = deps.auth_provider.get_current_auth_context()
        authorize_tool_execution(auth, "get_payment_status")

        record = deps.payment_client.get_payment_status(
            payment_id,
            auth.to_merchant_context(),
            correlation_id=corr_id,
        )

        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.info(
            "[%s] MCP tool get_payment_status completed in %.1fms (payment_id=%s, status=%s).",
            corr_id,
            elapsed_ms,
            record.payment_id,
            record.status.value,
        )
        return PaymentStatusToolResponse(
            success=True,
            payment_id=str(record.payment_id),
            status=record.status.value,
            amount=f"{record.amount:.2f}",
            currency=record.currency,
            payment_method=record.payment_method,
            merchant_reference=record.merchant_reference,
            decline_code=record.decline_code,
            masked_card=_mask_last_four(record.card_last_four),
            platform_fee=f"{record.platform_fee:.2f}",
            created_at=record.created_at.isoformat(),
            updated_at=record.updated_at.isoformat(),
            message=f"Payment {record.payment_id} is currently {record.status.value}.",
        )
    except MCPToolError as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool get_payment_status denied/invalid in %.1fms (%s).",
            corr_id,
            elapsed_ms,
            exc.error_code,
        )
        return PaymentStatusToolResponse(
            success=False,
            error_code=exc.error_code,
            message=exc.message,
        )
    except PayLiteClientError as exc:
        code, safe_msg = sanitize_client_error(exc)
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool get_payment_status client error in %.1fms (%s).",
            corr_id,
            elapsed_ms,
            code,
        )
        return PaymentStatusToolResponse(
            success=False,
            error_code=code,
            message=safe_msg,
        )
    except Exception as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.error(
            "[%s] Unexpected error in get_payment_status after %.1fms: %s",
            corr_id,
            elapsed_ms,
            type(exc).__name__,
        )
        return PaymentStatusToolResponse(
            success=False,
            error_code="INTERNAL_ERROR",
            message="Unable to retrieve payment status at this time.",
        )
