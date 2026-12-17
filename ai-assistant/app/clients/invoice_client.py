"""Read-only Invoice client interface and mock/REST adapters simulating Module 4 (Invoices)."""

from abc import ABC, abstractmethod
import logging
from pathlib import Path
from typing import Any
from uuid import UUID

import httpx

from app.clients.base import (
    MerchantIdentity,
    build_downstream_auth_headers,
    get_file_lock,
    paginate_items,
    read_json_file,
    resolve_correlation_id,
    resolve_merchant_id,
    resolve_uuid,
    validate_pagination,
)
from app.clients.exceptions import (
    BackendNotImplementedError,
    InvalidClientRequestError,
    InvoiceNotFoundError,
    MerchantAccessDeniedError,
)
from app.schemas.invoice import InvoiceRecord, InvoiceStatus, PaginatedInvoices

logger = logging.getLogger(__name__)


class InvoiceClient(ABC):
    """Read-only client interface for querying merchant-owned invoices."""

    @abstractmethod
    def get_invoice(
        self,
        invoice_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> InvoiceRecord:
        """Fetch an invoice record owned by `merchant_id`."""

    @abstractmethod
    def list_invoices(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        status: InvoiceStatus | str | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedInvoices:
        """Return paginated invoices owned by `merchant_id`, sorted newest first."""


class MockInvoiceClient(InvoiceClient):
    """Read-only JSON-backed InvoiceClient reading `tools/mock_invoices.json`."""

    def __init__(self, data_file: Path | str) -> None:
        self.data_file = Path(data_file)

    def get_invoice(
        self,
        invoice_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> InvoiceRecord:
        corr_id = resolve_correlation_id(correlation_id)
        target_invoice_id = resolve_uuid(invoice_id, "invoice_id", correlation_id=corr_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        raw_match = self._find_invoice_dict(dataset.get("invoices", []), target_invoice_id)
        if raw_match is None:
            logger.info("[%s] Invoice %s not found.", corr_id, target_invoice_id)
            raise InvoiceNotFoundError(
                f"Invoice '{target_invoice_id}' was not found.",
                correlation_id=corr_id,
            )

        record = InvoiceRecord.model_validate(raw_match)
        if record.merchant_id != requesting_merchant_id:
            logger.warning(
                "[%s] Merchant %s denied access to invoice %s.",
                corr_id,
                requesting_merchant_id,
                target_invoice_id,
            )
            raise MerchantAccessDeniedError(correlation_id=corr_id)

        logger.info(
            "[%s] Retrieved invoice %s (%s) for merchant %s.",
            corr_id,
            record.invoice_id,
            record.status.value,
            requesting_merchant_id,
        )
        return record

    def list_invoices(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        status: InvoiceStatus | str | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedInvoices:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        validate_pagination(limit, page, correlation_id=corr_id)

        status_filter: InvoiceStatus | None = None
        if status is not None:
            try:
                status_filter = InvoiceStatus(status)
            except ValueError as exc:
                raise InvalidClientRequestError(
                    f"Unsupported invoice status filter: '{status}'.",
                    correlation_id=corr_id,
                ) from exc

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        invoices = [
            InvoiceRecord.model_validate(item)
            for item in dataset.get("invoices", [])
            if UUID(str(item["merchant_id"])) == requesting_merchant_id
        ]

        if status_filter is not None:
            invoices = [inv for inv in invoices if inv.status == status_filter]

        invoices.sort(key=lambda inv: inv.created_at, reverse=True)
        page_items, total_items, total_pages = paginate_items(
            invoices,
            page=page,
            limit=limit,
        )

        logger.info(
            "[%s] Listed %d/%d invoice(s) for merchant %s (page=%d, limit=%d).",
            corr_id,
            len(page_items),
            total_items,
            requesting_merchant_id,
            page,
            limit,
        )
        return PaginatedInvoices(
            items=page_items,
            page=page,
            limit=limit,
            total_items=total_items,
            total_pages=total_pages,
        )

    @staticmethod
    def _find_invoice_dict(
        invoices: list[dict[str, Any]],
        invoice_id: UUID,
    ) -> dict[str, Any] | None:
        target = str(invoice_id)
        for item in invoices:
            if str(item.get("invoice_id", "")).lower() == target:
                return item
        return None


class RestInvoiceClient(InvoiceClient):
    """Placeholder REST adapter for Module 4 (Invoices) pending Day 4 integration."""

    def __init__(self, base_url: str, timeout: float | httpx.Timeout = 10.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout

    @staticmethod
    def _build_headers(
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> dict[str, str]:
        """Construct request-scoped Bearer headers for downstream Module 4 requests."""
        return build_downstream_auth_headers(merchant_id, correlation_id=correlation_id)

    def get_invoice(
        self,
        invoice_id: UUID | str,
        merchant_id: MerchantIdentity,
        *,
        correlation_id: str | None = None,
    ) -> InvoiceRecord:
        raise BackendNotImplementedError(
            "RestInvoiceClient is not yet enabled; configure INVOICE_BACKEND=mock until Day 4 integration.",
            correlation_id=correlation_id,
        )

    def list_invoices(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        status: InvoiceStatus | str | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedInvoices:
        raise BackendNotImplementedError(
            "RestInvoiceClient is not yet enabled; configure INVOICE_BACKEND=mock until Day 4 integration.",
            correlation_id=correlation_id,
        )
