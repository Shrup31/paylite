"""MCP tool: create_refund — two-step confirmed refund execution via PaymentClient."""

from decimal import Decimal, InvalidOperation
import logging
import time

from app.auth.authorization import authorize_tool_execution
from app.clients.base import resolve_correlation_id, resolve_uuid
from app.clients.exceptions import InsufficientRefundableAmountError, PayLiteClientError
from app.mcp.dependencies import MCPDependencies
from app.mcp.errors import InvalidToolInputError, MCPToolError, sanitize_client_error
from app.mcp.schemas import CreateRefundResponse
from app.schemas.payment import quantize_money

logger = logging.getLogger(__name__)


def _parse_optional_amount(amount: Decimal | str | int | float | None) -> Decimal | None:
    """Convert tool-boundary amount representation into a quantized Decimal (> 0)."""
    if amount is None:
        return None
    if isinstance(amount, bool):
        raise InvalidToolInputError("Refund amount must be a valid decimal number.")
    try:
        # Convert JSON numeric values via str() once at the tool boundary before Decimal math.
        parsed = quantize_money(str(amount))
    except (TypeError, ValueError, InvalidOperation) as exc:
        raise InvalidToolInputError(f"Invalid refund amount: {exc}") from exc

    if not parsed.is_finite() or parsed <= Decimal("0.00"):
        raise InvalidToolInputError("Refund amount must be greater than 0.00.")
    return parsed


def execute_create_refund(
    *,
    payment_id: str,
    amount: Decimal | str | int | float | None = None,
    confirmation_token: str | None = None,
    reason: str | None = None,
    deps: MCPDependencies,
) -> CreateRefundResponse:
    """Execute two-step `create_refund`: issue confirmation first, execute only with token."""
    corr_id = resolve_correlation_id(None)
    start = time.perf_counter()

    try:
        auth = deps.auth_provider.get_current_auth_context()
        authorize_tool_execution(auth, "create_refund")
        merchant_id = auth.require_merchant_id()

        merchant_ctx = auth.to_merchant_context()
        payment_uuid = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        parsed_amount = _parse_optional_amount(amount)

        # Step 1: No confirmation token -> verify eligibility and return CONFIRMATION_REQUIRED.
        if confirmation_token is None:
            payment = deps.payment_client.get_payment_status(
                payment_uuid,
                merchant_ctx,
                correlation_id=corr_id,
            )
            remaining = deps.payment_client.get_remaining_refundable_amount(
                payment_uuid,
                merchant_ctx,
                correlation_id=corr_id,
            )
            if remaining <= Decimal("0.00"):
                raise InsufficientRefundableAmountError(
                    f"Payment '{payment_uuid}' has no remaining refundable amount.",
                    correlation_id=corr_id,
                )

            target_amount = remaining if parsed_amount is None else parsed_amount
            if target_amount > remaining:
                raise InsufficientRefundableAmountError(
                    f"Requested refund {target_amount:.2f} {payment.currency} exceeds "
                    f"remaining refundable amount {remaining:.2f} {payment.currency}.",
                    correlation_id=corr_id,
                )

            refund_type = "FULL" if target_amount == payment.amount else "PARTIAL"
            record = deps.confirmation_service.issue_token(
                merchant_id=merchant_id,
                payment_id=payment.payment_id,
                amount=target_amount,
                currency=payment.currency,
                refund_type=refund_type,
                reason=reason,
            )

            elapsed_ms = (time.perf_counter() - start) * 1000.0
            logger.info(
                "[%s] Issued refund confirmation token for payment=%s amount=%s %s (%s) in %.1fms.",
                corr_id,
                payment.payment_id,
                f"{target_amount:.2f}",
                payment.currency,
                refund_type,
                elapsed_ms,
            )
            return CreateRefundResponse(
                success=True,
                status="CONFIRMATION_REQUIRED",
                payment_id=str(payment.payment_id),
                amount=f"{target_amount:.2f}",
                currency=payment.currency,
                refund_type=refund_type,
                remaining_refundable_amount=f"{remaining:.2f}",
                confirmation_token=record.token,
                expires_at=record.expires_at.isoformat(),
                message=(
                    f"Confirmation required to process a {refund_type.lower()} refund of "
                    f"{target_amount:.2f} {payment.currency} for payment {payment.payment_id}. "
                    f"Re-invoke create_refund with confirmation_token to execute."
                ),
            )

        # Step 2: Explicit confirmation token provided -> validate, execute refund, consume token.
        record = deps.confirmation_service.validate_for_execution(
            token=confirmation_token,
            merchant_id=merchant_id,
            payment_id=payment_uuid,
            amount=parsed_amount,
        )

        try:
            refund = deps.payment_client.create_refund(
                record.payment_id,
                merchant_ctx,
                record.amount,
                record.idempotency_key,
                reason=record.reason or reason,
                correlation_id=corr_id,
            )
        except Exception:
            deps.confirmation_service.release_execution(record.token)
            raise
        deps.confirmation_service.mark_consumed(record.token)

        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.info(
            "[%s] Confirmed and executed refund=%s for payment=%s amount=%s %s in %.1fms.",
            corr_id,
            refund.refund_id,
            refund.payment_id,
            f"{refund.amount:.2f}",
            refund.currency,
            elapsed_ms,
        )
        return CreateRefundResponse(
            success=True,
            status=refund.status.value,
            payment_id=str(refund.payment_id),
            refund_id=str(refund.refund_id),
            amount=f"{refund.amount:.2f}",
            currency=refund.currency,
            refund_type=record.refund_type,
            idempotency_key=refund.idempotency_key,
            created_at=refund.created_at.isoformat(),
            message=(
                f"Refund {refund.refund_id} of {refund.amount:.2f} {refund.currency} "
                f"for payment {refund.payment_id} completed with status {refund.status.value}."
            ),
        )
    except MCPToolError as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool create_refund rejected in %.1fms (%s): %s",
            corr_id,
            elapsed_ms,
            exc.error_code,
            exc.message,
        )
        return CreateRefundResponse(
            success=False,
            status="ERROR",
            error_code=exc.error_code,
            message=exc.message,
        )
    except PayLiteClientError as exc:
        code, safe_msg = sanitize_client_error(exc)
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.warning(
            "[%s] MCP tool create_refund client error in %.1fms (%s).",
            corr_id,
            elapsed_ms,
            code,
        )
        return CreateRefundResponse(
            success=False,
            status="ERROR",
            error_code=code,
            message=safe_msg,
        )
    except Exception as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.error(
            "[%s] Unexpected error in create_refund after %.1fms: %s",
            corr_id,
            elapsed_ms,
            type(exc).__name__,
        )
        return CreateRefundResponse(
            success=False,
            status="ERROR",
            error_code="INTERNAL_ERROR",
            message="Unable to process refund request at this time.",
        )
