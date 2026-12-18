"""MCP tool: get_balance — retrieves authoritative merchant balance via LedgerClient."""

import logging
import time

from app.auth.authorization import authorize_tool_execution
from app.clients.base import resolve_correlation_id
from app.clients.exceptions import PayLiteClientError
from app.mcp.dependencies import MCPDependencies
from app.mcp.errors import MCPToolError, sanitize_client_error
from app.mcp.schemas import GetBalanceResponse

logger = logging.getLogger(__name__)


def execute_get_balance(
    *,
    currency: str = "INR",
    deps: MCPDependencies,
) -> GetBalanceResponse:
    """Execute the `get_balance` tool using the shared read-only `LedgerClient`."""
    corr_id = resolve_correlation_id(None)
    start = time.perf_counter()

    try:
        auth = deps.auth_provider.get_current_auth_context()
        authorize_tool_execution(auth, "get_balance")

        balance = deps.ledger_client.get_balance(
            auth.to_merchant_context(),
            currency=currency,
            correlation_id=corr_id,
        )

        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.info(
            "[%s] MCP tool get_balance completed in %.1fms (currency=%s).",
            corr_id,
            elapsed_ms,
            balance.currency,
        )
        return GetBalanceResponse(
            success=True,
            merchant_id=str(balance.merchant_id),
            account_id=str(balance.account_id),
            balance=f"{balance.available_balance:.2f}",
            currency=balance.currency,
            updated_at=balance.updated_at.isoformat(),
            message=f"Available {balance.currency} balance is {balance.available_balance:.2f}.",
        )
    except MCPToolError as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool get_balance denied/invalid in %.1fms (%s).",
            corr_id,
            elapsed_ms,
            exc.error_code,
        )
        return GetBalanceResponse(
            success=False,
            error_code=exc.error_code,
            message=exc.message,
        )
    except PayLiteClientError as exc:
        code, safe_msg = sanitize_client_error(exc)
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool get_balance client error in %.1fms (%s).",
            corr_id,
            elapsed_ms,
            code,
        )
        return GetBalanceResponse(
            success=False,
            error_code=code,
            message=safe_msg,
        )
    except Exception as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.error(
            "[%s] Unexpected error in get_balance after %.1fms: %s",
            corr_id,
            elapsed_ms,
            type(exc).__name__,
        )
        return GetBalanceResponse(
            success=False,
            error_code="INTERNAL_ERROR",
            message="Unable to retrieve ledger balance at this time.",
        )
