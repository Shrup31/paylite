"""Payment client interface and mock/REST adapters simulating Module 2 (Payments)."""

from abc import ABC, abstractmethod
from datetime import datetime
from decimal import Decimal
import logging
from pathlib import Path
from typing import Any
from uuid import UUID, uuid4

import httpx

from app.clients.base import (
    MerchantIdentity,
    build_downstream_auth_headers,
    get_file_lock,
    paginate_items,
    read_json_file,
    request_downstream_json,
    request_downstream_json_payload,
    resolve_correlation_id,
    resolve_merchant_id,
    resolve_uuid,
    utc_now_iso,
    validate_pagination,
    write_json_file_atomic,
)
from app.clients.exceptions import (
    DownstreamBadResponseError,
    IdempotencyConflictError,
    InsufficientRefundableAmountError,
    InvalidClientRequestError,
    InvalidPaymentStateError,
    MerchantAccessDeniedError,
    MockDataError,
    PaymentNotFoundError,
    RefundHistoryUnavailableError,
)
from app.schemas.payment import (
    PaginatedPayments,
    PaymentRecord,
    PaymentRefundSummary,
    PaymentStatus,
    quantize_money,
)
from app.schemas.refund import RefundRecord, RefundStatus

logger = logging.getLogger(__name__)

_NON_REFUNDABLE_STATES = {
    PaymentStatus.CREATED,
    PaymentStatus.AUTHORIZED,
    PaymentStatus.FAILED,
    PaymentStatus.CANCELLED,
}


def compute_payment_refund_summary(
    payment: PaymentRecord,
    raw_refunds: list[dict[str, Any]] | None = None,
    *,
    correlation_id: str | None = None,
) -> PaymentRefundSummary:
    """Authoritatively compute refundable base, already refunded, and remaining refundable amounts."""
    base_amount = quantize_money(payment.amount)
    if payment.status in _NON_REFUNDABLE_STATES:
        return PaymentRefundSummary(
            payment=payment,
            refundable_base_amount=base_amount,
            already_refunded_amount=Decimal("0.00"),
            remaining_refundable_amount=Decimal("0.00"),
            is_refund_eligible=False,
        )

    if raw_refunds is not None:
        already_refunded = sum(
            (
                quantize_money(r["amount"])
                for r in raw_refunds
                if UUID(str(r["payment_id"])) == payment.payment_id
                and str(r.get("status", "")).upper()
                in {RefundStatus.PENDING.value, RefundStatus.PROCESSED.value}
            ),
            Decimal("0.00"),
        )
        already_refunded = quantize_money(already_refunded)
        if payment.status == PaymentStatus.REFUNDED:
            return PaymentRefundSummary(
                payment=payment,
                refundable_base_amount=base_amount,
                already_refunded_amount=max(already_refunded, base_amount),
                remaining_refundable_amount=Decimal("0.00"),
                is_refund_eligible=False,
            )
        if payment.status == PaymentStatus.PARTIALLY_REFUNDED and already_refunded <= Decimal("0.00"):
            raise RefundHistoryUnavailableError(
                "Refund transaction history for this partially refunded payment returned no completed "
                "refund records, so the remaining refundable amount cannot be verified.",
                correlation_id=correlation_id,
            )
        remaining = max(Decimal("0.00"), quantize_money(base_amount - already_refunded))
        return PaymentRefundSummary(
            payment=payment,
            refundable_base_amount=base_amount,
            already_refunded_amount=already_refunded,
            remaining_refundable_amount=remaining,
            is_refund_eligible=remaining > Decimal("0.00"),
        )

    if payment.status == PaymentStatus.REFUNDED:
        return PaymentRefundSummary(
            payment=payment,
            refundable_base_amount=base_amount,
            already_refunded_amount=base_amount,
            remaining_refundable_amount=Decimal("0.00"),
            is_refund_eligible=False,
        )

    if payment.remaining_refundable_amount is not None:
        remaining = max(Decimal("0.00"), quantize_money(payment.remaining_refundable_amount))
        already_refunded = max(Decimal("0.00"), quantize_money(base_amount - remaining))
        return PaymentRefundSummary(
            payment=payment,
            refundable_base_amount=base_amount,
            already_refunded_amount=already_refunded,
            remaining_refundable_amount=remaining,
            is_refund_eligible=remaining > Decimal("0.00"),
        )

    if payment.status == PaymentStatus.PARTIALLY_REFUNDED:
        raise RefundHistoryUnavailableError(
            "Refund transaction history could not be retrieved for this partially refunded payment, "
            "so the remaining refundable amount cannot be verified.",
            correlation_id=correlation_id,
        )

    return PaymentRefundSummary(
        payment=payment,
        refundable_base_amount=base_amount,
        already_refunded_amount=Decimal("0.00"),
        remaining_refundable_amount=base_amount,
        is_refund_eligible=base_amount > Decimal("0.00"),
    )


class PaymentClient(ABC):
    """Abstract client interface for querying payments and creating refunds."""

    @abstractmethod
    def get_payment_status(
        self,   
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRecord:
        """Fetch a single payment record owned by `merchant_id`."""

    @abstractmethod
    def list_recent_payments(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        status: PaymentStatus | str | None = None,
        created_from: datetime | None = None,
        created_to: datetime | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedPayments:
        """Return paginated payments owned by `merchant_id`, sorted newest first."""

    @abstractmethod
    def get_remaining_refundable_amount(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> Decimal:
        """Return the remaining refundable amount for a payment owned by `merchant_id`."""

    def list_payment_refunds(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> list[RefundRecord]:
        """Return refund transactions associated with `payment_id` for `merchant_id`."""
        corr_id = resolve_correlation_id(correlation_id)
        raise RefundHistoryUnavailableError(correlation_id=corr_id)

    def get_refund_summary_for_payment(
        self,
        payment: PaymentRecord,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRefundSummary:
        """Return authoritative refund summary for an already-fetched `PaymentRecord`."""
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        if payment.merchant_id != requesting_merchant_id:
            raise MerchantAccessDeniedError(correlation_id=corr_id)
        if payment.status in _NON_REFUNDABLE_STATES:
            return compute_payment_refund_summary(payment, None)
        remaining = quantize_money(
            self.get_remaining_refundable_amount(
                payment.payment_id,
                merchant_id,
                correlation_id=corr_id,
            )
        )
        already_refunded = (
            quantize_money(payment.amount)
            if payment.status == PaymentStatus.REFUNDED
            else max(Decimal("0.00"), quantize_money(payment.amount - remaining))
        )
        return PaymentRefundSummary(
            payment=payment,
            refundable_base_amount=quantize_money(payment.amount),
            already_refunded_amount=already_refunded,
            remaining_refundable_amount=remaining,
            is_refund_eligible=remaining > Decimal("0.00")
            and payment.status != PaymentStatus.REFUNDED,
        )

    def get_refund_summary(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRefundSummary:
        """Fetch payment and compute its authoritative refund summary."""
        corr_id = resolve_correlation_id(correlation_id)
        payment = self.get_payment_status(payment_id, merchant_id, correlation_id=corr_id)
        return self.get_refund_summary_for_payment(payment, merchant_id, correlation_id=corr_id)

    @abstractmethod
    def create_refund(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        amount: Decimal | str | int,
        idempotency_key: str,
        *,
        reason: str | None = None,
        correlation_id: str | None = None,
    ) -> RefundRecord:
        """Create a full or partial refund for a captured payment with idempotency protection."""


class MockPaymentClient(PaymentClient):
    """JSON-backed mock PaymentClient reading and updating `tools/mock_payments.json`."""

    def __init__(self, data_file: Path | str) -> None:
        self.data_file = Path(data_file)

    def get_payment_status(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRecord:
        corr_id = resolve_correlation_id(correlation_id)
        target_payment_id = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        raw_payments = dataset.get("payments", [])
        raw_match = self._find_payment_dict(raw_payments, target_payment_id)
        if raw_match is None:
            logger.info("[%s] Payment %s not found.", corr_id, target_payment_id)
            raise PaymentNotFoundError(
                f"Payment '{target_payment_id}' was not found.",
                correlation_id=corr_id,
            )

        record = PaymentRecord.model_validate(raw_match)
        if record.merchant_id != requesting_merchant_id:
            logger.warning(
                "[%s] Merchant %s denied access to payment %s.",
                corr_id,
                requesting_merchant_id,
                target_payment_id,
            )
            raise MerchantAccessDeniedError(correlation_id=corr_id)

        logger.info(
            "[%s] Retrieved payment %s (status=%s) for merchant %s.",
            corr_id,
            record.payment_id,
            record.status.value,
            requesting_merchant_id,
        )
        return record

    def list_recent_payments(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        status: PaymentStatus | str | None = None,
        created_from: datetime | None = None,
        created_to: datetime | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedPayments:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        validate_pagination(limit, page, correlation_id=corr_id)

        status_filter: PaymentStatus | None = None
        if status is not None:
            try:
                status_filter = PaymentStatus(status)
            except ValueError as exc:
                raise InvalidClientRequestError(
                    f"Unsupported payment status filter: '{status}'.",
                    correlation_id=corr_id,
                ) from exc

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        records = [
            PaymentRecord.model_validate(item)
            for item in dataset.get("payments", [])
            if UUID(str(item["merchant_id"])) == requesting_merchant_id
        ]

        if status_filter is not None:
            records = [r for r in records if r.status == status_filter]
        if created_from is not None:
            records = [r for r in records if r.created_at >= created_from]
        if created_to is not None:
            records = [r for r in records if r.created_at <= created_to]

        records.sort(key=lambda r: r.created_at, reverse=True)
        page_items, total_items, total_pages = paginate_items(records, page=page, limit=limit)

        logger.info(
            "[%s] Listed %d/%d payment(s) for merchant %s (page=%d, limit=%d).",
            corr_id,
            len(page_items),
            total_items,
            requesting_merchant_id,
            page,
            limit,
        )
        return PaginatedPayments(
            items=page_items,
            page=page,
            limit=limit,
            total_items=total_items,
            total_pages=total_pages,
        )

    @staticmethod
    def _extract_refunds_list(
        dataset: dict[str, Any],
        *,
        correlation_id: str,
    ) -> list[dict[str, Any]]:
        raw_refunds = dataset.get("refunds")
        if not isinstance(raw_refunds, list):
            raise MockDataError(
                f"Mock payments dataset is missing a valid 'refunds' list (got {type(raw_refunds).__name__}).",
                correlation_id=correlation_id,
            )
        return raw_refunds

    def list_payment_refunds(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> list[RefundRecord]:
        corr_id = resolve_correlation_id(correlation_id)
        target_payment_id = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        raw_payments = dataset.get("payments", [])
        raw_payment = self._find_payment_dict(raw_payments, target_payment_id)
        if raw_payment is None:
            raise PaymentNotFoundError(
                f"Payment '{target_payment_id}' was not found.",
                correlation_id=corr_id,
            )
        payment = PaymentRecord.model_validate(raw_payment)
        if payment.merchant_id != requesting_merchant_id:
            raise MerchantAccessDeniedError(correlation_id=corr_id)

        raw_refunds = self._extract_refunds_list(dataset, correlation_id=corr_id)
        records = [
            RefundRecord.model_validate(item)
            for item in raw_refunds
            if UUID(str(item["payment_id"])) == target_payment_id
        ]
        records.sort(key=lambda r: r.created_at)
        return records

    def get_refund_summary_for_payment(
        self,
        payment: PaymentRecord,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRefundSummary:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        if payment.merchant_id != requesting_merchant_id:
            raise MerchantAccessDeniedError(correlation_id=corr_id)
        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)
        raw_refunds = self._extract_refunds_list(dataset, correlation_id=corr_id)
        return compute_payment_refund_summary(payment, raw_refunds, correlation_id=corr_id)

    def get_refund_summary(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRefundSummary:
        corr_id = resolve_correlation_id(correlation_id)
        target_payment_id = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        raw_payments = dataset.get("payments", [])
        raw_refunds = self._extract_refunds_list(dataset, correlation_id=corr_id)
        raw_payment = self._find_payment_dict(raw_payments, target_payment_id)
        if raw_payment is None:
            raise PaymentNotFoundError(
                f"Payment '{target_payment_id}' was not found.",
                correlation_id=corr_id,
            )

        payment = PaymentRecord.model_validate(raw_payment)
        if payment.merchant_id != requesting_merchant_id:
            raise MerchantAccessDeniedError(correlation_id=corr_id)

        return compute_payment_refund_summary(payment, raw_refunds, correlation_id=corr_id)

    def get_remaining_refundable_amount(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> Decimal:
        corr_id = resolve_correlation_id(correlation_id)
        summary = self.get_refund_summary(payment_id, merchant_id, correlation_id=corr_id)
        if summary.payment.status in _NON_REFUNDABLE_STATES:
            raise InvalidPaymentStateError(
                f"Cannot refund payment '{summary.payment.payment_id}' with status '{summary.payment.status.value}'.",
                correlation_id=corr_id,
            )
        return summary.remaining_refundable_amount

    def create_refund(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        amount: Decimal | str | int,
        idempotency_key: str,
        *,
        reason: str | None = None,
        correlation_id: str | None = None,
    ) -> RefundRecord:
        corr_id = resolve_correlation_id(correlation_id)
        target_payment_id = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)

        if not isinstance(idempotency_key, str) or not idempotency_key.strip():
            raise InvalidClientRequestError(
                "idempotency_key must be a non-empty string.",
                correlation_id=corr_id,
            )
        normalized_key = idempotency_key.strip()
        if len(normalized_key) > 100:
            raise InvalidClientRequestError(
                "idempotency_key must not exceed 100 characters.",
                correlation_id=corr_id,
            )

        try:
            refund_amount = quantize_money(amount)
        except (TypeError, ValueError, ArithmeticError) as exc:
            raise InvalidClientRequestError(
                f"Invalid refund amount: {exc}",
                correlation_id=corr_id,
            ) from exc

        if refund_amount <= Decimal("0.00"):
            raise InvalidClientRequestError(
                "Refund amount must be greater than 0.00.",
                correlation_id=corr_id,
            )

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)
            raw_payments: list[dict[str, Any]] = dataset.setdefault("payments", [])
            raw_refunds: list[dict[str, Any]] = dataset.setdefault("refunds", [])

            raw_payment = self._find_payment_dict(raw_payments, target_payment_id)
            if raw_payment is None:
                raise PaymentNotFoundError(
                    f"Payment '{target_payment_id}' was not found.",
                    correlation_id=corr_id,
                )

            payment = PaymentRecord.model_validate(raw_payment)
            if payment.merchant_id != requesting_merchant_id:
                logger.warning(
                    "[%s] Merchant %s denied refund on payment %s.",
                    corr_id,
                    requesting_merchant_id,
                    target_payment_id,
                )
                raise MerchantAccessDeniedError(correlation_id=corr_id)

            # Check idempotency key before mutating or rejecting already-completed retries.
            existing_refund = self._find_refund_by_idempotency(raw_refunds, normalized_key)
            if existing_refund is not None:
                existing_record = RefundRecord.model_validate(existing_refund)
                if (
                    existing_record.payment_id != target_payment_id
                    or existing_record.merchant_id != requesting_merchant_id
                    or existing_record.amount != refund_amount
                ):
                    raise IdempotencyConflictError(
                        f"Idempotency key '{normalized_key}' was already used with different refund parameters.",
                        correlation_id=corr_id,
                    )
                logger.info(
                    "[%s] Returning idempotent refund %s for key '%s'.",
                    corr_id,
                    existing_record.refund_id,
                    normalized_key,
                )
                return existing_record

            summary = compute_payment_refund_summary(payment, raw_refunds, correlation_id=corr_id)
            if summary.payment.status in _NON_REFUNDABLE_STATES:
                raise InvalidPaymentStateError(
                    f"Cannot refund payment '{target_payment_id}' with status '{payment.status.value}'.",
                    correlation_id=corr_id,
                )

            already_refunded = summary.already_refunded_amount
            remaining_refundable = summary.remaining_refundable_amount

            if payment.status == PaymentStatus.REFUNDED or remaining_refundable <= Decimal("0.00"):
                raise InsufficientRefundableAmountError(
                    f"Payment '{target_payment_id}' has no remaining refundable amount.",
                    correlation_id=corr_id,
                )

            if refund_amount > remaining_refundable:
                raise InsufficientRefundableAmountError(
                    f"Requested refund {refund_amount} {payment.currency} exceeds remaining "
                    f"refundable amount {remaining_refundable} {payment.currency}.",
                    correlation_id=corr_id,
                )

            now_iso = utc_now_iso()
            new_refund = RefundRecord(
                refund_id=uuid4(),
                payment_id=payment.payment_id,
                merchant_id=payment.merchant_id,
                amount=refund_amount,
                currency=payment.currency,
                status=RefundStatus.PROCESSED,
                idempotency_key=normalized_key,
                reason=reason,
                created_at=now_iso,
            )

            new_total_refunded = already_refunded + refund_amount
            new_status = (
                PaymentStatus.REFUNDED
                if new_total_refunded >= payment.amount
                else PaymentStatus.PARTIALLY_REFUNDED
            )

            raw_refunds.append(
                {
                    "refund_id": str(new_refund.refund_id),
                    "payment_id": str(new_refund.payment_id),
                    "merchant_id": str(new_refund.merchant_id),
                    "amount": f"{new_refund.amount:.2f}",
                    "currency": new_refund.currency,
                    "status": new_refund.status.value,
                    "idempotency_key": new_refund.idempotency_key,
                    "reason": new_refund.reason,
                    "created_at": now_iso,
                }
            )
            raw_payment["status"] = new_status.value
            raw_payment["updated_at"] = now_iso

            write_json_file_atomic(self.data_file, dataset, correlation_id=corr_id)

        logger.info(
            "[%s] Simulated refund %s (%s %s) on payment %s; new status=%s.",
            corr_id,
            new_refund.refund_id,
            new_refund.amount,
            new_refund.currency,
            target_payment_id,
            new_status.value,
        )
        return new_refund

    @staticmethod
    def _find_payment_dict(
        payments: list[dict[str, Any]],
        payment_id: UUID,
    ) -> dict[str, Any] | None:
        target = str(payment_id)
        for item in payments:
            if str(item.get("payment_id", "")).lower() == target:
                return item
        return None

    @staticmethod
    def _find_refund_by_idempotency(
        refunds: list[dict[str, Any]],
        idempotency_key: str,
    ) -> dict[str, Any] | None:
        for item in refunds:
            if item.get("idempotency_key") == idempotency_key:
                return item
        return None


class RestPaymentClient(PaymentClient):
    """HTTP REST adapter integrating with Module 2 (Payments) APIs."""

    def __init__(
        self,
        base_url: str,
        timeout: float | httpx.Timeout = 10.0,
        *,
        http_client: httpx.Client | None = None,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout
        self._owns_http_client = http_client is None
        self._http_client = http_client or httpx.Client(
            timeout=timeout,
            limits=httpx.Limits(max_connections=20, max_keepalive_connections=10),
        )

    def close(self) -> None:
        """Close the owned pooled HTTP client if created by this instance."""
        if self._owns_http_client and self._http_client is not None:
            self._http_client.close()

    @staticmethod
    def _build_headers(
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
        idempotency_key: str | None = None,
        content_type: str | None = None,
    ) -> dict[str, str]:
        """Construct request-scoped Bearer headers for Module 2 REST requests."""
        headers = build_downstream_auth_headers(merchant_id, correlation_id=correlation_id)
        if idempotency_key:
            headers["Idempotency-Key"] = idempotency_key
        if content_type:
            headers["Content-Type"] = content_type
        return headers

    @staticmethod
    def _map_payment_record(
        raw: dict[str, Any],
        *,
        correlation_id: str,
    ) -> PaymentRecord:
        try:
            remaining_val: str | None = None
            if raw.get("remainingRefundableAmount") is not None:
                remaining_val = str(raw["remainingRefundableAmount"])
            elif raw.get("remaining_refundable_amount") is not None:
                remaining_val = str(raw["remaining_refundable_amount"])
            else:
                refunded_raw = (
                    raw.get("totalRefundedAmount")
                    if raw.get("totalRefundedAmount") is not None
                    else raw.get("refundedAmount")
                )
                if refunded_raw is not None:
                    computed = quantize_money(str(raw["amount"])) - quantize_money(str(refunded_raw))
                    remaining_val = f"{max(Decimal('0.00'), computed):.2f}"
                elif isinstance(raw.get("refunds"), list):
                    summed = sum(
                        (
                            quantize_money(str(r["amount"]))
                            for r in raw["refunds"]
                            if str(r.get("status", "")).upper()
                            in {RefundStatus.PENDING.value, RefundStatus.PROCESSED.value}
                        ),
                        Decimal("0.00"),
                    )
                    computed = quantize_money(str(raw["amount"])) - summed
                    remaining_val = f"{max(Decimal('0.00'), computed):.2f}"

            mapped = {
                "payment_id": raw["paymentId"],
                "merchant_id": raw["merchantId"],
                "amount": str(raw["amount"]),
                "currency": raw["currency"],
                "payment_method": raw["method"],
                "status": raw["status"],
                "merchant_reference": raw["merchantReference"],
                "decline_code": raw.get("failureReason"),
                "card_last_four": raw.get("cardLastFour"),
                "platform_fee": str(raw["fee"]) if raw.get("fee") is not None else "0.00",
                "remaining_refundable_amount": remaining_val,
                "created_at": raw["createdAt"],
                "updated_at": raw.get("updatedAt") or raw["createdAt"],
            }
            return PaymentRecord.model_validate(mapped)
        except Exception as exc:
            raise DownstreamBadResponseError(correlation_id=correlation_id) from exc

    def get_payment_status(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRecord:
        corr_id = resolve_correlation_id(correlation_id)
        target_payment_id = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        headers = self._build_headers(merchant_id, correlation_id=corr_id)

        payload = request_downstream_json(
            http_client=self._http_client,
            base_url=self.base_url,
            timeout=self.timeout,
            method="GET",
            path=f"/api/payments/{target_payment_id}",
            headers=headers,
            correlation_id=corr_id,
            downstream_service="payments",
            not_found_error_factory=lambda detail, cid: PaymentNotFoundError(
                detail or f"Payment '{target_payment_id}' was not found.",
                correlation_id=cid,
            ),
        )
        record = self._map_payment_record(payload, correlation_id=corr_id)
        if record.merchant_id != requesting_merchant_id:
            raise MerchantAccessDeniedError(correlation_id=corr_id)
        return record

    def list_recent_payments(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        status: PaymentStatus | str | None = None,
        created_from: datetime | None = None,
        created_to: datetime | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedPayments:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        validate_pagination(limit, page, correlation_id=corr_id)

        params: dict[str, Any] = {
            "page": page - 1,
            "size": limit,
            "sortBy": "createdAt",
            "sortDirection": "desc",
        }
        if status is not None:
            try:
                status_filter = status if isinstance(status, PaymentStatus) else PaymentStatus(status)
            except ValueError as exc:
                raise InvalidClientRequestError(
                    f"Unsupported payment status filter: '{status}'.",
                    correlation_id=corr_id,
                ) from exc
            params["status"] = status_filter.value
        if created_from is not None:
            params["fromDate"] = created_from.isoformat().replace("+00:00", "Z")
        if created_to is not None:
            params["toDate"] = created_to.isoformat().replace("+00:00", "Z")

        headers = self._build_headers(merchant_id, correlation_id=corr_id)
        payload = request_downstream_json(
            http_client=self._http_client,
            base_url=self.base_url,
            timeout=self.timeout,
            method="GET",
            path="/api/payments",
            headers=headers,
            params=params,
            correlation_id=corr_id,
            downstream_service="payments",
        )

        raw_content = payload.get("content")
        if not isinstance(raw_content, list):
            raise DownstreamBadResponseError(correlation_id=corr_id)

        items: list[PaymentRecord] = []
        for entry in raw_content:
            if not isinstance(entry, dict):
                raise DownstreamBadResponseError(correlation_id=corr_id)
            record = self._map_payment_record(entry, correlation_id=corr_id)
            if record.merchant_id != requesting_merchant_id:
                raise MerchantAccessDeniedError(correlation_id=corr_id)
            items.append(record)

        try:
            raw_page = int(payload.get("page", page - 1))
            raw_size = int(payload.get("size", limit))
            total_elements = int(payload.get("totalElements", len(items)))
            total_pages = int(payload.get("totalPages", 0))
        except (TypeError, ValueError) as exc:
            raise DownstreamBadResponseError(correlation_id=corr_id) from exc

        return PaginatedPayments(
            items=items,
            page=max(raw_page + 1, 1),
            limit=max(raw_size, 1),
            total_items=max(total_elements, 0),
            total_pages=max(total_pages, 0),
        )

    @staticmethod
    def _normalize_refund_status(raw_status: Any) -> str:
        if raw_status is None:
            return RefundStatus.PROCESSED.value
        upper = str(raw_status).strip().upper()
        if upper in {"PROCESSED", "COMPLETED", "SUCCESS", "SUCCEEDED"}:
            return RefundStatus.PROCESSED.value
        if upper in {"FAILED", "REJECTED", "CANCELLED"}:
            return RefundStatus.FAILED.value
        if upper == "PENDING":
            return RefundStatus.PENDING.value
        raise ValueError(f"Unsupported refund status: {raw_status!r}")

    @classmethod
    def _map_refund_record(
        cls,
        entry: dict[str, Any],
        *,
        target_payment_id: UUID,
        requesting_merchant_id: UUID,
        correlation_id: str,
    ) -> RefundRecord:
        if not isinstance(entry, dict):
            raise DownstreamBadResponseError(correlation_id=correlation_id)
        try:
            raw_refund_id = entry.get("refundId") if entry.get("refundId") is not None else entry["refund_id"]
            refund_id = UUID(str(raw_refund_id))
            raw_payment_id = (
                entry.get("paymentId")
                if entry.get("paymentId") is not None
                else entry.get("payment_id", target_payment_id)
            )
            entry_payment_id = UUID(str(raw_payment_id))
            if entry_payment_id != target_payment_id:
                raise ValueError("Mismatched paymentId in refund history response.")

            raw_merchant = entry.get("merchantId") if entry.get("merchantId") is not None else entry.get("merchant_id")
            if raw_merchant is not None and UUID(str(raw_merchant)) != requesting_merchant_id:
                raise MerchantAccessDeniedError(correlation_id=correlation_id)

            raw_created = entry.get("createdAt") if entry.get("createdAt") is not None else entry["created_at"]
            return RefundRecord(
                refund_id=refund_id,
                payment_id=entry_payment_id,
                merchant_id=requesting_merchant_id,
                amount=str(entry["amount"]),
                currency=str(entry["currency"]),
                status=cls._normalize_refund_status(entry.get("status")),
                idempotency_key=str(
                    entry.get("idempotencyKey") or entry.get("idempotency_key") or f"rest-{refund_id}"
                ),
                reason=entry.get("reason"),
                created_at=raw_created,
            )
        except MerchantAccessDeniedError:
            raise
        except Exception as exc:
            raise DownstreamBadResponseError(correlation_id=correlation_id) from exc

    def list_payment_refunds(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> list[RefundRecord]:
        corr_id = resolve_correlation_id(correlation_id)
        target_payment_id = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        headers = self._build_headers(merchant_id, correlation_id=corr_id)
        path = f"/api/payments/{target_payment_id}/refunds"

        payload = request_downstream_json_payload(
            http_client=self._http_client,
            base_url=self.base_url,
            timeout=self.timeout,
            method="GET",
            path=path,
            headers=headers,
            correlation_id=corr_id,
            downstream_service="payments",
            not_found_error_factory=lambda detail, cid: PaymentNotFoundError(
                detail or f"Payment '{target_payment_id}' was not found.",
                correlation_id=cid,
            ),
        )

        raw_entries: list[Any] = []
        if isinstance(payload, list):
            raw_entries.extend(payload)
        elif isinstance(payload, dict) and isinstance(payload.get("content"), list):
            # Support paginated refund-history responses by retrieving every page.
            raw_entries.extend(payload["content"])
            current_page = int(payload.get("page", 0))
            page_size = int(payload.get("size", len(payload["content"]) or 100))
            total_pages = payload.get("totalPages")
            is_last = payload.get("last")
            max_pages = 100
            while (
                is_last is False
                or (is_last is None and total_pages is not None and current_page + 1 < int(total_pages))
            ):
                current_page += 1
                if current_page >= max_pages:
                    raise DownstreamBadResponseError(correlation_id=corr_id)
                next_payload = request_downstream_json(
                    http_client=self._http_client,
                    base_url=self.base_url,
                    timeout=self.timeout,
                    method="GET",
                    path=path,
                    headers=headers,
                    params={"page": current_page, "size": page_size},
                    correlation_id=corr_id,
                    downstream_service="payments",
                    not_found_error_factory=lambda detail, cid: PaymentNotFoundError(
                        detail or f"Payment '{target_payment_id}' was not found.",
                        correlation_id=cid,
                    ),
                )
                next_content = next_payload.get("content")
                if not isinstance(next_content, list):
                    raise DownstreamBadResponseError(correlation_id=corr_id)
                raw_entries.extend(next_content)
                total_pages = next_payload.get("totalPages", total_pages)
                is_last = next_payload.get("last")
                if not next_content:
                    break
        else:
            raise DownstreamBadResponseError(correlation_id=corr_id)

        records = [
            self._map_refund_record(
                entry,
                target_payment_id=target_payment_id,
                requesting_merchant_id=requesting_merchant_id,
                correlation_id=corr_id,
            )
            for entry in raw_entries
        ]
        records.sort(key=lambda r: r.created_at)
        logger.info(
            "[%s] Retrieved %d refund record(s) for payment %s via %s.",
            corr_id,
            len(records),
            target_payment_id,
            path,
        )
        return records

    def get_refund_summary_for_payment(
        self,
        payment: PaymentRecord,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRefundSummary:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        if payment.merchant_id != requesting_merchant_id:
            raise MerchantAccessDeniedError(correlation_id=corr_id)

        if payment.status in _NON_REFUNDABLE_STATES or payment.status in {
            PaymentStatus.CAPTURED,
            PaymentStatus.REFUNDED,
        }:
            return compute_payment_refund_summary(payment, None, correlation_id=corr_id)

        refunds = self.list_payment_refunds(
            payment.payment_id,
            merchant_id,
            correlation_id=corr_id,
        )
        raw_refunds = [
            {
                "payment_id": str(refund.payment_id),
                "amount": f"{refund.amount:.2f}",
                "status": refund.status.value,
            }
            for refund in refunds
        ]
        return compute_payment_refund_summary(payment, raw_refunds, correlation_id=corr_id)

    def get_refund_summary(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> PaymentRefundSummary:
        corr_id = resolve_correlation_id(correlation_id)
        payment = self.get_payment_status(payment_id, merchant_id, correlation_id=corr_id)
        return self.get_refund_summary_for_payment(payment, merchant_id, correlation_id=corr_id)

    def get_remaining_refundable_amount(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> Decimal:
        corr_id = resolve_correlation_id(correlation_id)
        summary = self.get_refund_summary(payment_id, merchant_id, correlation_id=corr_id)
        if summary.payment.status in _NON_REFUNDABLE_STATES:
            raise InvalidPaymentStateError(
                f"Payment '{summary.payment.payment_id}' with status '{summary.payment.status.value}' cannot be refunded.",
                correlation_id=corr_id,
            )
        return summary.remaining_refundable_amount

    def create_refund(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        amount: Decimal | str | int,
        idempotency_key: str,
        *,
        reason: str | None = None,
        correlation_id: str | None = None,
    ) -> RefundRecord:
        corr_id = resolve_correlation_id(correlation_id)
        target_payment_id = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)

        if not isinstance(idempotency_key, str) or not idempotency_key.strip():
            raise InvalidClientRequestError(
                "idempotency_key must be a non-empty string.",
                correlation_id=corr_id,
            )
        clean_key = idempotency_key.strip()

        try:
            refund_amount = quantize_money(amount)
        except (TypeError, ValueError) as exc:
            raise InvalidClientRequestError(
                f"Invalid refund amount: {exc}",
                correlation_id=corr_id,
            ) from exc
        if refund_amount <= Decimal("0.00"):
            raise InvalidClientRequestError(
                "Refund amount must be greater than 0.00.",
                correlation_id=corr_id,
            )

        headers = self._build_headers(
            merchant_id,
            correlation_id=corr_id,
            idempotency_key=clean_key,
            content_type="application/json",
        )
        # Emit an exact decimal JSON number for BigDecimal compatibility.
        body = f'{{"amount": {refund_amount:.2f}}}'
        payload = request_downstream_json(
            http_client=self._http_client,
            base_url=self.base_url,
            timeout=self.timeout,
            method="POST",
            path=f"/api/payments/{target_payment_id}/refund",
            headers=headers,
            content=body,
            correlation_id=corr_id,
            downstream_service="payments",
            not_found_error_factory=lambda detail, cid: PaymentNotFoundError(
                detail or f"Payment '{target_payment_id}' was not found.",
                correlation_id=cid,
            ),
        )
        try:
            return RefundRecord(
                refund_id=UUID(str(payload["refundId"])),
                payment_id=UUID(str(payload["paymentId"])),
                merchant_id=requesting_merchant_id,
                amount=str(payload["amount"]),
                currency=str(payload["currency"]),
                status=RefundStatus.PROCESSED,
                idempotency_key=clean_key,
                reason=reason,
                created_at=payload["createdAt"],
            )
        except Exception as exc:
            raise DownstreamBadResponseError(correlation_id=corr_id) from exc
