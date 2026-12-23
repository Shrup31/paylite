"""MCP tool: get_payment_status — fetches merchant-scoped payment status via PaymentClient."""

from decimal import Decimal
import logging
import time

from app.auth.authorization import authorize_tool_execution
from app.clients.base import resolve_correlation_id
from app.clients.exceptions import InvalidPaymentStateError, PayLiteClientError
from app.mcp.dependencies import MCPDependencies
from app.mcp.errors import MCPToolError, sanitize_client_error
from app.mcp.schemas import PaymentStatusToolResponse
from app.schemas.payment import (
    PaymentRecord,
    PaymentRefundSummary,
    PaymentStatus,
    format_currency_amount,
    quantize_money,
)

logger = logging.getLogger(__name__)


def _mask_last_four(last_four: str | None) -> str | None:
    return f"****{last_four}" if last_four else None


def _resolve_refund_summary(
    record: PaymentRecord,
    merchant_ctx,
    deps: MCPDependencies,
    *,
    corr_id: str,
) -> PaymentRefundSummary:
    """Resolve authoritative refund summary for `record` via the shared PaymentClient helper."""
    if hasattr(deps.payment_client, "get_refund_summary_for_payment"):
        return deps.payment_client.get_refund_summary_for_payment(
            record,
            merchant_ctx,
            correlation_id=corr_id,
        )

    base = quantize_money(record.amount)
    if record.status == PaymentStatus.REFUNDED:
        return PaymentRefundSummary(
            payment=record,
            refundable_base_amount=base,
            already_refunded_amount=base,
            remaining_refundable_amount=Decimal("0.00"),
            is_refund_eligible=False,
        )
    if hasattr(deps.payment_client, "get_remaining_refundable_amount"):
        try:
            rem = quantize_money(
                deps.payment_client.get_remaining_refundable_amount(
                    record.payment_id,
                    merchant_ctx,
                    correlation_id=corr_id,
                )
            )
            already = max(Decimal("0.00"), quantize_money(base - rem))
            return PaymentRefundSummary(
                payment=record,
                refundable_base_amount=base,
                already_refunded_amount=already,
                remaining_refundable_amount=rem,
                is_refund_eligible=rem > Decimal("0.00"),
            )
        except InvalidPaymentStateError:
            return PaymentRefundSummary(
                payment=record,
                refundable_base_amount=base,
                already_refunded_amount=Decimal("0.00"),
                remaining_refundable_amount=Decimal("0.00"),
                is_refund_eligible=False,
            )

    eligible = record.status in {PaymentStatus.CAPTURED, PaymentStatus.PARTIALLY_REFUNDED}
    return PaymentRefundSummary(
        payment=record,
        refundable_base_amount=base,
        already_refunded_amount=Decimal("0.00"),
        remaining_refundable_amount=base if eligible else Decimal("0.00"),
        is_refund_eligible=eligible,
    )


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

        merchant_ctx = auth.to_merchant_context()
        record = deps.payment_client.get_payment_status(
            payment_id,
            merchant_ctx,
            correlation_id=corr_id,
        )
        summary = _resolve_refund_summary(record, merchant_ctx, deps, corr_id=corr_id)

        orig_str = format_currency_amount(
            summary.refundable_base_amount,
            record.currency,
            always_two_decimals=True,
        )
        rem_str = format_currency_amount(
            summary.remaining_refundable_amount,
            record.currency,
            always_two_decimals=True,
        )
        already_str = format_currency_amount(
            summary.already_refunded_amount,
            record.currency,
            always_two_decimals=True,
        )
        if record.status == PaymentStatus.REFUNDED or summary.remaining_refundable_amount <= Decimal("0.00"):
            msg = (
                f"Payment {record.payment_id} is currently {record.status.value}. "
                "This payment has already been fully refunded. No additional amount is refundable. "
                f"The remaining refundable amount for this payment is {rem_str}. "
                f"{already_str} has already been refunded."
            )
        elif summary.already_refunded_amount > Decimal("0.00") or record.status == PaymentStatus.PARTIALLY_REFUNDED:
            msg = (
                f"Payment {record.payment_id} is currently {record.status.value}. "
                f"The original payment was {orig_str}. "
                f"You have already received {already_str} in refunds. "
                f"The remaining refundable amount is {rem_str}."
            )
        elif summary.is_refund_eligible:
            msg = (
                f"Payment {record.payment_id} is currently {record.status.value}. "
                f"The remaining refundable amount for this payment is {rem_str}."
            )
        else:
            msg = (
                f"Payment {record.payment_id} is currently {record.status.value}. "
                f"The remaining refundable amount for this payment is {rem_str}."
            )

        elapsed_ms = (time.perf_counter() - start) * 1000.0
        logger.info(
            "[%s] MCP tool get_payment_status completed in %.1fms (payment_id=%s, status=%s, remaining=%s).",
            corr_id,
            elapsed_ms,
            record.payment_id,
            record.status.value,
            f"{summary.remaining_refundable_amount:.2f}",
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
            already_refunded_amount=f"{summary.already_refunded_amount:.2f}",
            remaining_refundable_amount=f"{summary.remaining_refundable_amount:.2f}",
            created_at=record.created_at.isoformat(),
            updated_at=record.updated_at.isoformat(),
            message=msg,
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
        if code == "REFUND_HISTORY_UNAVAILABLE":
            safe_msg = (
                "Refund transaction history could not be retrieved for this payment, "
                "so the remaining refundable amount cannot be verified."
            )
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
