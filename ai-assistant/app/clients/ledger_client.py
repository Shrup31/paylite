"""Read-only Ledger client interface and mock/REST adapters simulating Module 3 (Wallet & Ledger)."""

from abc import ABC, abstractmethod
import logging
from pathlib import Path
from uuid import UUID

from app.clients.base import (
    MerchantIdentity,
    get_file_lock,
    paginate_items,
    read_json_file,
    resolve_correlation_id,
    resolve_merchant_id,
    validate_pagination,
)
from app.clients.exceptions import (
    BackendNotImplementedError,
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
                UUID(str(raw_account["merchant_id"])) == requesting_merchant_id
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
    """Placeholder REST adapter for Module 3 (Ledger) pending Day 4 integration."""

    def __init__(self, base_url: str, timeout: float = 10.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout

    def get_balance(
        self,
        merchant_id: MerchantIdentity,
        currency: str = "INR",
        *,
        correlation_id: str | None = None,
    ) -> MerchantBalance:
        raise BackendNotImplementedError(
            "RestLedgerClient is not yet enabled; configure LEDGER_BACKEND=mock until Day 4 integration.",
            correlation_id=correlation_id,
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
        raise BackendNotImplementedError(
            "RestLedgerClient is not yet enabled; configure LEDGER_BACKEND=mock until Day 4 integration.",
            correlation_id=correlation_id,
        )
