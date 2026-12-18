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
    PaymentNotFoundError,
)
from app.schemas.payment import (
    PaginatedPayments,
    PaymentRecord,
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

    def get_remaining_refundable_amount(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> Decimal:
        corr_id = resolve_correlation_id(correlation_id)
        target_payment_id = resolve_uuid(payment_id, "payment_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        raw_payments = dataset.get("payments", [])
        raw_refunds = dataset.get("refunds", [])
        raw_payment = self._find_payment_dict(raw_payments, target_payment_id)
        if raw_payment is None:
            raise PaymentNotFoundError(
                f"Payment '{target_payment_id}' was not found.",
                correlation_id=corr_id,
            )

        payment = PaymentRecord.model_validate(raw_payment)
        if payment.merchant_id != requesting_merchant_id:
            raise MerchantAccessDeniedError(correlation_id=corr_id)

        if payment.status in _NON_REFUNDABLE_STATES:
            raise InvalidPaymentStateError(
                f"Cannot refund payment '{target_payment_id}' with status '{payment.status.value}'.",
                correlation_id=corr_id,
            )

        if payment.status == PaymentStatus.REFUNDED:
            return Decimal("0.00")

        already_refunded = sum(
            (
                quantize_money(r["amount"])
                for r in raw_refunds
                if UUID(str(r["payment_id"])) == target_payment_id
                and str(r.get("status")) in {RefundStatus.PENDING.value, RefundStatus.PROCESSED.value}
            ),
            Decimal("0.00"),
        )
        remaining = payment.amount - already_refunded
        return max(Decimal("0.00"), quantize_money(remaining))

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

            if payment.status in _NON_REFUNDABLE_STATES:
                raise InvalidPaymentStateError(
                    f"Cannot refund payment '{target_payment_id}' with status '{payment.status.value}'.",
                    correlation_id=corr_id,
                )

            already_refunded = sum(
                (
                    quantize_money(r["amount"])
                    for r in raw_refunds
                    if UUID(str(r["payment_id"])) == target_payment_id
                    and str(r.get("status")) in {RefundStatus.PENDING.value, RefundStatus.PROCESSED.value}
                ),
                Decimal("0.00"),
            )
            remaining_refundable = payment.amount - already_refunded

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

    def get_remaining_refundable_amount(
        self,
        payment_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> Decimal:
        corr_id = resolve_correlation_id(correlation_id)
        payment = self.get_payment_status(payment_id, merchant_id, correlation_id=corr_id)
        if payment.status == PaymentStatus.REFUNDED:
            return Decimal("0.00")
        if payment.status in _NON_REFUNDABLE_STATES:
            raise InvalidPaymentStateError(
                f"Payment '{payment.payment_id}' with status '{payment.status.value}' cannot be refunded.",
                correlation_id=corr_id,
            )
        # Note: Module 2 PaymentHistoryResponse does not expose remainingRefundableAmount
        # for PARTIALLY_REFUNDED payments; Module 2 enforces the exact limit on POST /refund.
        return payment.amount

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
