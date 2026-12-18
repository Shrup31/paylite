"""Dependency injection container wiring existing PayLite clients, RAG, and auth for MCP."""

import threading
from typing import TYPE_CHECKING

from app.auth.auth_context import (
    AuthContextProvider,
    DevAuthContextProvider,
    RequestScopedAuthContextProvider,
)
from app.clients.factory import get_ledger_client, get_payment_client
from app.clients.ledger_client import LedgerClient
from app.clients.payment_client import PaymentClient
from app.config.settings import Settings, get_settings
from app.mcp.confirmation import (
    InMemoryRefundConfirmationService,
    RefundConfirmationService,
)

if TYPE_CHECKING:
    from app.rag.query_service import QueryService


class MCPDependencies:
    """Holds reusable service, client, auth, and confirmation dependencies for MCP tools."""

    def __init__(
        self,
        *,
        settings: Settings | None = None,
        query_service: "QueryService | None" = None,
        payment_client: PaymentClient | None = None,
        ledger_client: LedgerClient | None = None,
        auth_provider: AuthContextProvider | None = None,
        confirmation_service: RefundConfirmationService | None = None,
    ) -> None:
        self.settings = settings or get_settings()
        self._query_service = query_service
        self._owns_query_service = query_service is None
        self._query_service_lock = threading.Lock()
        self.payment_client = payment_client or get_payment_client(self.settings)
        self.ledger_client = ledger_client or get_ledger_client(self.settings)
        if auth_provider is not None:
            self.auth_provider = auth_provider
        elif self.settings.is_dev_mock_auth_enabled:
            self.auth_provider = RequestScopedAuthContextProvider(
                fallback=DevAuthContextProvider()
            )
        else:
            self.auth_provider = RequestScopedAuthContextProvider()
        self.confirmation_service = (
            confirmation_service or InMemoryRefundConfirmationService()
        )

    def get_query_service(self) -> "QueryService":
        """Return the shared `QueryService`, initializing it lazily if not already supplied."""
        if self._query_service is None:
            with self._query_service_lock:
                if self._query_service is None:
                    from app.rag.query_service import QueryService

                    self._query_service = QueryService(settings=self.settings)
        return self._query_service

    def close(self) -> None:
        """Release owned resources on shutdown."""
        if self._owns_query_service and self._query_service is not None:
            self._query_service.close()
        for client in (self.payment_client, self.ledger_client):
            close_fn = getattr(client, "close", None)
            if callable(close_fn):
                close_fn()
