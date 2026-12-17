"""Read-only Ledger client interface and mock/REST adapters simulating Module 3 (Wallet & Ledger)."""

from abc import ABC, abstractmethod
from decimal import Decimal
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
    request_downstream_json,
    resolve_correlation_id,
    resolve_merchant_id,
    validate_pagination,
)
from app.clients.exceptions import (
    DownstreamBadResponseError,
    InvalidClientRequestError,
    LedgerAccountNotFoundError,
)
from app.schemas.ledger import (
    LedgerTransaction,
    LedgerTransactionType,
    MerchantBalance,
    PaginatedLedgerTransactions,
)

logger = logging.getLogger(__name__)


class LedgerClient(ABC):
    """Read-only client interface for querying merchant balances and ledger transactions."""

    @abstractmethod
    def get_balance(
        self,
        merchant_id: MerchantIdentity,
        currency: str = "INR",
        *,
        correlation_id: str | None = None,
    ) -> MerchantBalance:
        """Fetch the requesting merchant's available wallet balance for `currency`."""

    @abstractmethod
    def list_recent_transactions(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        transaction_type: LedgerTransactionType | str | None = None,
        currency: str | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedLedgerTransactions:
        """Return paginated ledger transactions owned by `merchant_id`, newest first."""


class MockLedgerClient(LedgerClient):
    """Read-only JSON-backed LedgerClient reading `tools/mock_ledger.json`."""

    def __init__(self, data_file: Path | str) -> None:
        self.data_file = Path(data_file)

    def get_balance(
        self,
        merchant_id: MerchantIdentity,
        currency: str = "INR",
        *,
        correlation_id: str | None = None,
    ) -> MerchantBalance:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)

        if not isinstance(currency, str) or len(currency.strip()) != 3:
            raise InvalidClientRequestError(
                f"Currency must be a 3-letter ISO code, got '{currency}'.",
                correlation_id=corr_id,
            )
        target_currency = currency.strip().upper()

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        for raw_account in dataset.get("accounts", []):
            if (
                UUID(str(raw_account["merchant_id"]).strip()) == requesting_merchant_id
                and str(raw_account["currency"]).strip().upper() == target_currency
            ):
                balance = MerchantBalance.model_validate(raw_account)
                logger.info(
                    "[%s] Retrieved %s balance for merchant %s (account=%s).",
                    corr_id,
                    balance.currency,
                    requesting_merchant_id,
                    balance.account_id,
                )
                return balance

        logger.info(
            "[%s] No %s ledger account found for merchant %s.",
            corr_id,
            target_currency,
            requesting_merchant_id,
        )
        raise LedgerAccountNotFoundError(
            f"No {target_currency} ledger account exists for merchant '{requesting_merchant_id}'.",
            correlation_id=corr_id,
        )

    def list_recent_transactions(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        transaction_type: LedgerTransactionType | str | None = None,
        currency: str | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedLedgerTransactions:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        validate_pagination(limit, page, correlation_id=corr_id)

        type_filter: LedgerTransactionType | None = None
        if transaction_type is not None:
            try:
                type_filter = LedgerTransactionType(transaction_type)
            except ValueError as exc:
                raise InvalidClientRequestError(
                    f"Unsupported ledger transaction type: '{transaction_type}'.",
                    correlation_id=corr_id,
                ) from exc

        currency_filter: str | None = None
        if currency is not None:
            if len(currency.strip()) != 3:
                raise InvalidClientRequestError(
                    f"Currency must be a 3-letter ISO code, got '{currency}'.",
                    correlation_id=corr_id,
                )
            currency_filter = currency.strip().upper()

        lock = get_file_lock(self.data_file)
        with lock:
            dataset = read_json_file(self.data_file, correlation_id=corr_id)

        transactions = [
            LedgerTransaction.model_validate(item)
            for item in dataset.get("transactions", [])
            if UUID(str(item["merchant_id"])) == requesting_merchant_id
        ]

        if type_filter is not None:
            transactions = [t for t in transactions if t.transaction_type == type_filter]
        if currency_filter is not None:
            transactions = [t for t in transactions if t.currency == currency_filter]

        transactions.sort(key=lambda t: t.created_at, reverse=True)
        page_items, total_items, total_pages = paginate_items(
            transactions,
            page=page,
            limit=limit,
        )

        logger.info(
            "[%s] Listed %d/%d ledger transaction(s) for merchant %s (page=%d, limit=%d).",
            corr_id,
            len(page_items),
            total_items,
            requesting_merchant_id,
            page,
            limit,
        )
        return PaginatedLedgerTransactions(
            items=page_items,
            page=page,
            limit=limit,
            total_items=total_items,
            total_pages=total_pages,
        )


class RestLedgerClient(LedgerClient):
    """Read-only HTTP REST adapter integrating with Module 3 (Ledger) APIs."""

    _SUPPORTED_CURRENCIES = frozenset({"INR", "USD"})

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
    ) -> dict[str, str]:
        """Construct request-scoped Bearer headers for Module 3 REST requests."""
        return build_downstream_auth_headers(merchant_id, correlation_id=correlation_id)

    @classmethod
    def _validate_currency(cls, currency: str, *, correlation_id: str) -> str:
        if not isinstance(currency, str) or len(currency.strip()) != 3:
            raise InvalidClientRequestError(
                f"Currency must be a 3-letter ISO code, got '{currency}'.",
                correlation_id=correlation_id,
            )
        target = currency.strip().upper()
        if target not in cls._SUPPORTED_CURRENCIES:
            raise InvalidClientRequestError(
                f"Unsupported currency '{target}'. Supported currencies: INR, USD.",
                correlation_id=correlation_id,
            )
        return target

    def _discover_merchant_accounts(
        self,
        merchant_id: MerchantIdentity,
        requesting_merchant_id: UUID,
        *,
        correlation_id: str,
    ) -> list[dict[str, Any]]:
        """List authenticated merchant accounts via GET /api/v1/ledger/accounts."""
        headers = self._build_headers(merchant_id, correlation_id=correlation_id)
        accounts: list[dict[str, Any]] = []
        page_num = 0

        while True:
            payload = request_downstream_json(
                http_client=self._http_client,
                base_url=self.base_url,
                timeout=self.timeout,
                method="GET",
                path="/api/v1/ledger/accounts",
                headers=headers,
                params={"page": page_num, "size": 100, "sort": "createdAt,desc"},
                correlation_id=correlation_id,
                downstream_service="ledger",
            )
            content = payload.get("content")
            if not isinstance(content, list):
                raise DownstreamBadResponseError(correlation_id=correlation_id)

            for raw in content:
                if not isinstance(raw, dict):
                    raise DownstreamBadResponseError(correlation_id=correlation_id)
                raw_mid = raw.get("merchantId")
                if raw_mid is None:
                    continue
                try:
                    if UUID(str(raw_mid)) != requesting_merchant_id:
                        continue
                except ValueError as exc:
                    raise DownstreamBadResponseError(correlation_id=correlation_id) from exc
                if raw.get("accountType") == "MERCHANT_PAYABLE":
                    accounts.append(raw)

            try:
                total_pages = int(payload.get("totalPages", 1))
            except (TypeError, ValueError) as exc:
                raise DownstreamBadResponseError(correlation_id=correlation_id) from exc

            page_num += 1
            if page_num >= max(total_pages, 1):
                break

        return accounts

    def get_balance(
        self,
        merchant_id: MerchantIdentity,
        currency: str = "INR",
        *,
        correlation_id: str | None = None,
    ) -> MerchantBalance:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        target_currency = self._validate_currency(currency, correlation_id=corr_id)

        accounts = self._discover_merchant_accounts(
            merchant_id,
            requesting_merchant_id,
            correlation_id=corr_id,
        )
        matched = next(
            (
                acc
                for acc in accounts
                if str(acc.get("currency", "")).strip().upper() == target_currency
            ),
            None,
        )
        if matched is None:
            raise LedgerAccountNotFoundError(
                f"No {target_currency} ledger account exists for merchant '{requesting_merchant_id}'.",
                correlation_id=corr_id,
            )

        try:
            account_id = UUID(str(matched["id"]))
        except (KeyError, ValueError) as exc:
            raise DownstreamBadResponseError(correlation_id=corr_id) from exc

        headers = self._build_headers(merchant_id, correlation_id=corr_id)
        balance_payload = request_downstream_json(
            http_client=self._http_client,
            base_url=self.base_url,
            timeout=self.timeout,
            method="GET",
            path=f"/api/v1/ledger/accounts/{account_id}/balance",
            headers=headers,
            correlation_id=corr_id,
            downstream_service="ledger",
            not_found_error_factory=lambda detail, cid: LedgerAccountNotFoundError(
                detail or f"No {target_currency} ledger account exists.",
                correlation_id=cid,
            ),
        )
        try:
            return MerchantBalance(
                merchant_id=requesting_merchant_id,
                account_id=UUID(str(balance_payload["accountId"])),
                currency=str(balance_payload["currency"]),
                available_balance=str(balance_payload["balance"]),
                updated_at=balance_payload["asOf"],
            )
        except Exception as exc:
            raise DownstreamBadResponseError(correlation_id=corr_id) from exc

    def list_recent_transactions(
        self,
        merchant_id: MerchantIdentity,
        limit: int = 20,
        page: int = 1,
        *,
        transaction_type: LedgerTransactionType | str | None = None,
        currency: str | None = None,
        correlation_id: str | None = None,
    ) -> PaginatedLedgerTransactions:
        corr_id = resolve_correlation_id(correlation_id)
        requesting_merchant_id = resolve_merchant_id(merchant_id, correlation_id=corr_id)
        validate_pagination(limit, page, correlation_id=corr_id)

        type_filter: LedgerTransactionType | None = None
        if transaction_type is not None:
            try:
                type_filter = (
                    transaction_type
                    if isinstance(transaction_type, LedgerTransactionType)
                    else LedgerTransactionType(transaction_type)
                )
            except ValueError as exc:
                raise InvalidClientRequestError(
                    f"Unsupported transaction_type '{transaction_type}'.",
                    correlation_id=corr_id,
                ) from exc

        currency_filter: str | None = None
        if currency is not None:
            currency_filter = self._validate_currency(currency, correlation_id=corr_id)

        accounts = self._discover_merchant_accounts(
            merchant_id,
            requesting_merchant_id,
            correlation_id=corr_id,
        )
        if currency_filter is not None:
            accounts = [
                acc
                for acc in accounts
                if str(acc.get("currency", "")).strip().upper() == currency_filter
            ]

        collected: list[LedgerTransaction] = []
        headers = self._build_headers(merchant_id, correlation_id=corr_id)

        for acc in accounts:
            try:
                account_id = UUID(str(acc["id"]))
            except (KeyError, ValueError) as exc:
                raise DownstreamBadResponseError(correlation_id=corr_id) from exc

            stmt_payload = request_downstream_json(
                http_client=self._http_client,
                base_url=self.base_url,
                timeout=self.timeout,
                method="GET",
                path=f"/api/v1/ledger/accounts/{account_id}/statement",
                headers=headers,
                params={"page": 0, "size": 100, "sort": "createdAt,desc"},
                correlation_id=corr_id,
                downstream_service="ledger",
                not_found_error_factory=lambda detail, cid: LedgerAccountNotFoundError(
                    detail or f"Ledger account '{account_id}' not found.",
                    correlation_id=cid,
                ),
            )
            entries = stmt_payload.get("content")
            if not isinstance(entries, list):
                raise DownstreamBadResponseError(correlation_id=corr_id)

            for raw_entry in entries:
                if not isinstance(raw_entry, dict):
                    raise DownstreamBadResponseError(correlation_id=corr_id)
                tx_type_raw = str(raw_entry.get("transactionType", "")).strip()
                if tx_type_raw not in {t.value for t in LedgerTransactionType}:
                    continue
                tx_type = LedgerTransactionType(tx_type_raw)
                if type_filter is not None and tx_type != type_filter:
                    continue
                entry_type = str(raw_entry.get("entryType", "")).strip().upper()
                amt_str = str(raw_entry["amount"])
                debit_str = amt_str if entry_type == "DEBIT" else "0.00"
                credit_str = amt_str if entry_type == "CREDIT" else "0.00"
                try:
                    collected.append(
                        LedgerTransaction(
                            transaction_id=UUID(str(raw_entry["transactionId"])),
                            merchant_id=requesting_merchant_id,
                            reference_id=raw_entry.get("referenceId"),
                            transaction_type=tx_type,
                            amount=amt_str,
                            currency=str(raw_entry["currency"]),
                            debit=debit_str,
                            credit=credit_str,
                            description=f"{tx_type.value} {entry_type.lower()} entry",
                            created_at=raw_entry["createdAt"],
                        )
                    )
                except Exception as exc:
                    raise DownstreamBadResponseError(correlation_id=corr_id) from exc

        collected.sort(key=lambda t: t.created_at, reverse=True)
        page_items, total_items, total_pages = paginate_items(
            collected,
            page=page,
            limit=limit,
        )
        return PaginatedLedgerTransactions(
            items=page_items,
            page=page,
            limit=limit,
            total_items=total_items,
            total_pages=total_pages,
        )
