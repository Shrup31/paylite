"""MCP tool: create_refund — two-step confirmed refund execution via PaymentClient."""

from decimal import Decimal, InvalidOperation
import logging
import time

from app.auth.authorization import authorize_tool_execution
from app.clients.base import resolve_correlation_id, resolve_uuid
from app.clients.exceptions import (
    IdempotencyConflictError,
    InsufficientRefundableAmountError,
    InvalidClientRequestError,
    InvalidPaymentStateError,
    MerchantAccessDeniedError,
    PayLiteClientError,
    PaymentNotFoundError,
)
from app.mcp.dependencies import MCPDependencies
from app.mcp.errors import InvalidToolInputError, MCPToolError, sanitize_client_error
from app.mcp.schemas import CreateRefundResponse
from app.schemas.payment import (
    PaymentStatus,
    format_currency_amount,
    quantize_money,
)

logger = logging.getLogger(__name__)

_NON_REFUNDABLE_STATUSES = frozenset(
    {
        PaymentStatus.CREATED,
        PaymentStatus.AUTHORIZED,
        PaymentStatus.FAILED,
        PaymentStatus.CANCELLED,
    }
)
_DEFINITIVE_REJECTION_ERRORS = (
    InsufficientRefundableAmountError,
    InvalidPaymentStateError,
    PaymentNotFoundError,
    MerchantAccessDeniedError,
    IdempotencyConflictError,
    InvalidClientRequestError,
)


def _format_money(amount: Decimal, currency: str) -> str:
    """Format a monetary Decimal into a clean merchant-facing currency string."""
    return format_currency_amount(amount, currency, always_two_decimals=True)


def _parse_optional_amount(amount: Decimal | str | int | float | None) -> Decimal | None:
    """Convert tool-boundary amount representation into a quantized Decimal (> 0)."""
    if amount is None:
        return None
    if isinstance(amount, bool):
        raise InvalidToolInputError("Please enter a valid refund amount greater than zero.")
    try:
        # Convert JSON numeric values via str() once at the tool boundary before Decimal math.
        raw = Decimal(str(amount).strip())
    except (TypeError, ValueError, InvalidOperation) as exc:
        raise InvalidToolInputError("Please enter a valid numeric refund amount.") from exc

    if not raw.is_finite() or raw <= Decimal("0"):
        raise InvalidToolInputError("Refund amount must be greater than zero.")

    exponent = raw.normalize().as_tuple().exponent
    if isinstance(exponent, int) and exponent < -2:
        raise InvalidToolInputError("Refund amount can have at most 2 decimal places.")

    return quantize_money(raw)


def _validate_currency_precision(amount: Decimal, currency: str) -> None:
    """Validate currency code format and precision rules for the payment currency."""
    clean_currency = (currency or "").strip().upper()
    if len(clean_currency) != 3 or not clean_currency.isalpha():
        raise InvalidToolInputError("This payment does not have a valid currency code for refunds.")
    if clean_currency == "JPY" and amount != amount.to_integral_value():
        raise InvalidToolInputError("Refund amount for JPY must be a whole number.")


def _format_mcp_error(exc: MCPToolError) -> str:
    """Return a merchant-friendly error message for create_refund MCPToolError values."""
    if exc.error_code == "CONFIRMATION_TOKEN_EXPIRED":
        return (
            "Your refund confirmation has expired. "
            "Please submit the refund request again if you'd still like to proceed."
        )
    if exc.error_code == "INVALID_CONFIRMATION_TOKEN":
        return (
            "This refund confirmation is no longer valid. "
            "Please submit the refund request again if you'd still like to proceed."
        )
    if exc.error_code == "CONFIRMATION_TOKEN_ALREADY_USED":
        return (
            "This refund confirmation has already been used. "
            "Please submit a new refund request if you still need a refund."
        )
    if exc.error_code == "CONFIRMATION_MISMATCH":
        return (
            "The confirmation details do not match the pending refund request. "
            "Please start a new refund request."
        )
    return exc.message


def _format_client_error(exc: PayLiteClientError) -> tuple[str, str]:
    """Return `(error_code, merchant_friendly_message)` for create_refund client errors."""
    code, safe_msg = sanitize_client_error(exc)

    if code == "PAYMENT_NOT_FOUND":
        return code, "I couldn't find a payment with that ID. Please check the payment ID and try again."
    if code == "MERCHANT_ACCESS_DENIED":
        return (
            code,
            "You don't have permission to refund this payment because it does not belong to your merchant account.",
        )
    if code == "INVALID_PAYMENT_STATE":
        if "earlier refund" in exc.detail.lower() or "pending" in exc.detail.lower():
            return (
                code,
                "An earlier refund for this payment is still being processed. "
                "Please wait for it to finish before requesting another refund.",
            )
        if exc.detail.startswith("This payment is not eligible"):
            return code, exc.detail
        return code, "This payment is not eligible for a refund in its current state."
    if code == "INSUFFICIENT_REFUNDABLE_AMOUNT":
        if (
            exc.detail.startswith("This payment has only")
            or exc.detail.startswith("I couldn't initiate this refund because")
            or exc.detail.startswith("I couldn't complete this refund because")
            or exc.detail.startswith("This payment has already been fully refunded")
        ):
            return code, exc.detail
        if "no remaining refundable" in exc.detail.lower() or "already been fully refunded" in exc.detail.lower():
            return (
                code,
                "This payment has already been fully refunded. No additional amount is refundable.",
            )
        return (
            code,
            "I couldn't complete this refund because the requested amount exceeds "
            "the remaining refundable amount for this payment.",
        )
    if code == "REFUND_HISTORY_UNAVAILABLE":
        return (
            code,
            "I couldn't retrieve the refund transaction history for this payment, so I cannot "
            "verify the remaining refundable amount right now.",
        )
    if code == "INSUFFICIENT_BALANCE":
        if exc.detail.startswith("The requested refund is"):
            return code, exc.detail
        return (
            code,
            "Your available balance is insufficient for this refund. Please enter a lower amount.",
        )
    if code == "IDEMPOTENCY_CONFLICT":
        return (
            code,
            "A duplicate or conflicting refund request was detected. "
            "Please check your recent refunds before trying again.",
        )
    if code == "INVALID_REQUEST":
        lower_detail = exc.detail.lower()
        if "payment_id" in lower_detail or "uuid" in lower_detail:
            return code, "The payment ID provided is not valid. Please check the payment ID and try again."
        if "amount" in lower_detail:
            return code, "Please enter a valid refund amount greater than zero with at most 2 decimal places."
        return code, "The refund request could not be processed because some details are invalid."

    return code, safe_msg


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

        # Step 1: No confirmation token -> verify all eligibility rules before issuing token.
        if confirmation_token is None:
            payment = deps.payment_client.get_payment_status(
                payment_uuid,
                merchant_ctx,
                correlation_id=corr_id,
            )

            if payment.status in _NON_REFUNDABLE_STATUSES:
                raise InvalidPaymentStateError(
                    f"This payment is not eligible for a refund because its current status is "
                    f"{payment.status.value.lower()}.",
                    correlation_id=corr_id,
                )
            if payment.status == PaymentStatus.REFUNDED:
                raise InsufficientRefundableAmountError(
                    "This payment has already been fully refunded. No additional amount is refundable.",
                    correlation_id=corr_id,
                )

            if hasattr(deps.payment_client, "get_refund_summary_for_payment"):
                summary = deps.payment_client.get_refund_summary_for_payment(
                    payment,
                    merchant_ctx,
                    correlation_id=corr_id,
                )
                remaining = quantize_money(summary.remaining_refundable_amount)
                already_refunded = quantize_money(summary.already_refunded_amount)
            else:
                remaining = quantize_money(
                    deps.payment_client.get_remaining_refundable_amount(
                        payment_uuid,
                        merchant_ctx,
                        correlation_id=corr_id,
                    )
                )
                already_refunded = max(Decimal("0.00"), quantize_money(payment.amount - remaining))

            if remaining <= Decimal("0.00"):
                raise InsufficientRefundableAmountError(
                    "This payment has already been fully refunded. No additional amount is refundable.",
                    correlation_id=corr_id,
                )

            target_amount = remaining if parsed_amount is None else parsed_amount
            _validate_currency_precision(target_amount, payment.currency)

            if target_amount > remaining:
                rem_str = format_currency_amount(remaining, payment.currency, always_two_decimals=True)
                req_str = format_currency_amount(target_amount, payment.currency, always_two_decimals=True)
                if already_refunded > Decimal("0.00"):
                    already_str = format_currency_amount(
                        already_refunded,
                        payment.currency,
                        always_two_decimals=True,
                    )
                    raise InsufficientRefundableAmountError(
                        f"This payment has only {rem_str} remaining refundable. "
                        f"{already_str} has already been refunded. "
                        f"Your requested refund of {req_str} exceeds the remaining refundable amount.",
                        correlation_id=corr_id,
                    )
                raise InsufficientRefundableAmountError(
                    f"This payment has only {rem_str} remaining refundable. "
                    f"Your requested refund of {req_str} exceeds the remaining refundable amount.",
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
            formatted_total = _format_money(payment.amount, payment.currency)
            formatted_already = _format_money(already_refunded, payment.currency)
            formatted_amount = _format_money(target_amount, payment.currency)
            if parsed_amount is None:
                if already_refunded > Decimal("0.00") or payment.status == PaymentStatus.PARTIALLY_REFUNDED:
                    confirmation_message = (
                        f"The total payment was {formatted_total}. "
                        f"You have already received {formatted_already} in refunds. "
                        f"The remaining refundable amount is {formatted_amount}. "
                        f"Would you like me to proceed with a refund of {formatted_amount}?"
                    )
                else:
                    confirmation_message = (
                        f"The total payment was {formatted_total} and no refunds have been made yet. "
                        f"The full refundable amount is {formatted_amount}. "
                        "Would you like me to proceed with the refund?"
                    )
            else:
                confirmation_message = (
                    f"I can refund {formatted_amount} for this payment. "
                    "Would you like me to proceed?"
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
                message=confirmation_message,
            )

        # Step 2: Explicit confirmation token provided -> validate, revalidate limits, execute refund, consume token.
        record = deps.confirmation_service.validate_for_execution(
            token=confirmation_token,
            merchant_id=merchant_id,
            payment_id=payment_uuid,
            amount=parsed_amount,
        )

        try:
            # Revalidate remaining refundable amount immediately before final execution.
            if hasattr(deps.payment_client, "get_refund_summary"):
                latest_summary = deps.payment_client.get_refund_summary(
                    record.payment_id,
                    merchant_ctx,
                    correlation_id=corr_id,
                )
                latest_remaining = quantize_money(latest_summary.remaining_refundable_amount)
            elif hasattr(deps.payment_client, "get_remaining_refundable_amount"):
                latest_remaining = quantize_money(
                    deps.payment_client.get_remaining_refundable_amount(
                        record.payment_id,
                        merchant_ctx,
                        correlation_id=corr_id,
                    )
                )
            else:
                latest_remaining = None

            if latest_remaining is not None:
                if latest_remaining <= Decimal("0.00"):
                    raise InsufficientRefundableAmountError(
                        "This payment has already been fully refunded. No additional amount is refundable.",
                        correlation_id=corr_id,
                    )
                if record.amount > latest_remaining:
                    raise InsufficientRefundableAmountError(
                        f"I couldn't complete this refund because {_format_money(record.amount, record.currency)} "
                        f"exceeds the remaining refundable amount of {_format_money(latest_remaining, record.currency)} "
                        "for this payment.",
                        correlation_id=corr_id,
                    )

            refund = deps.payment_client.create_refund(
                record.payment_id,
                merchant_ctx,
                record.amount,
                record.idempotency_key,
                reason=record.reason or reason,
                correlation_id=corr_id,
            )
        except _DEFINITIVE_REJECTION_ERRORS:
            deps.confirmation_service.mark_consumed(record.token)
            raise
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
        formatted_refund_amount = _format_money(refund.amount, refund.currency)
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
                f"Your refund of {formatted_refund_amount} has been processed successfully!\n\n"
                f"Refund reference: {refund.refund_id}"
            ),
        )
    except MCPToolError as exc:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        friendly_msg = _format_mcp_error(exc)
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
            message=friendly_msg,
        )
    except PayLiteClientError as exc:
        code, friendly_msg = _format_client_error(exc)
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
            message=friendly_msg,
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
            message="We couldn't process your refund request right now. Please try again in a moment.",
        )
