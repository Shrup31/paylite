"""Authentication context models, errors, and request-scoped providers for PayLite Module 5."""

from abc import ABC, abstractmethod
from collections.abc import Iterator
from contextlib import contextmanager
from contextvars import ContextVar
import os
from uuid import UUID

from pydantic import BaseModel, Field

from app.clients.base import MerchantContext
from app.clients.exceptions import MerchantAccessDeniedError, PayLiteClientError

# Fixed development identity aligned with paylite/tools/mock_*.json (Merchant 1).
DEV_TEST_USER_ID = UUID("99999999-9999-4999-8999-999999999901")
DEV_TEST_MERCHANT_ID = UUID("11111111-1111-4111-8111-111111111111")
DEV_TEST_ROLE = "MERCHANT_ADMIN"
# Aligned with Module 1 seeded MERCHANT_ADMIN grants (002-seed-roles-permissions.sql).
DEV_TEST_PERMISSIONS = [
    "ASSISTANT_USE",
    "PAYMENT_READ",
    "LEDGER_READ",
    "REFUND_CREATE",
]


class AuthenticationRequiredError(PayLiteClientError):
    """Raised when an operation requires an authenticated context and none is active."""

    def __init__(
        self,
        detail: str = "Authentication credentials were not provided.",
    ) -> None:
        super().__init__(
            detail,
            code="AUTHENTICATION_REQUIRED",
            status_code=401,
            title="Authentication Required",
        )
        self.error_code = self.code
        self.message = self.detail


class PermissionDeniedError(PayLiteClientError):
    """Raised when the current AuthContext lacks a required permission."""

    def __init__(self, permission: str) -> None:
        detail = f"Permission '{permission}' is required for this operation."
        super().__init__(
            detail,
            code="PERMISSION_DENIED",
            status_code=403,
            title="Permission Denied",
        )
        self.error_code = self.code
        self.message = self.detail


class MerchantScopeError(MerchantAccessDeniedError):
    """Raised when a merchant-scoped operation is invoked without an authorized merchant ID."""

    def __init__(
        self,
        detail: str = "Authenticated identity does not have an authorized merchant scope.",
    ) -> None:
        PayLiteClientError.__init__(
            self,
            detail,
            code="MERCHANT_SCOPE_REQUIRED",
            status_code=403,
            title="Merchant Scope Required",
        )
        self.error_code = self.code
        self.message = self.detail


class AuthContext(BaseModel):
    """Authenticated caller context derived from verified Module 1 JWT claims (or test fixtures)."""

    user_id: UUID
    merchant_id: UUID | None = None
    role: str = "MERCHANT_ADMIN"
    permissions: list[str] = Field(default_factory=list)
    is_development: bool = False
    # Held strictly in request scope for downstream Bearer propagation; never serialized or logged.
    access_token: str | None = Field(default=None, exclude=True, repr=False)

    def has_permission(self, permission: str) -> bool:
        """Return True if the identity holds the given case-sensitive permission."""
        return permission in self.permissions

    def require_permission(self, permission: str) -> None:
        """Raise `PermissionDeniedError` if `permission` is missing."""
        if not self.has_permission(permission):
            raise PermissionDeniedError(permission)

    def require_merchant_id(self) -> UUID:
        """Return verified `merchant_id` or raise `MerchantScopeError` (HTTP 403)."""
        if self.merchant_id is None:
            raise MerchantScopeError()
        return self.merchant_id

    def is_platform_admin(self) -> bool:
        """Return True when the authenticated role is `PLATFORM_ADMIN`."""
        return self.role == "PLATFORM_ADMIN"

    def to_merchant_context(self) -> MerchantContext:
        """Convert to `MerchantContext` expected by `app.clients`."""
        return MerchantContext(
            userId=self.user_id,
            merchantId=self.merchant_id,
            role=self.role,
            permissions=list(self.permissions),
            access_token=self.access_token,
        )


_REQUEST_AUTH_CONTEXT: ContextVar[AuthContext | None] = ContextVar(
    "paylite_request_auth_context",
    default=None,
)


def get_request_auth_context() -> AuthContext | None:
    """Return the active request-scoped `AuthContext`, if bound."""
    return _REQUEST_AUTH_CONTEXT.get()


def get_request_access_token() -> str | None:
    """Return the request-scoped raw Bearer access token, if bound (never log or expose)."""
    auth = _REQUEST_AUTH_CONTEXT.get()
    return auth.access_token if auth is not None else None


@contextmanager
def request_auth_scope(auth: AuthContext) -> Iterator[AuthContext]:
    """Bind an `AuthContext` strictly to the current async/sync execution context."""
    token = _REQUEST_AUTH_CONTEXT.set(auth)
    try:
        yield auth
    finally:
        _REQUEST_AUTH_CONTEXT.reset(token)


class AuthContextProvider(ABC):
    """Replaceable interface for resolving the current caller's `AuthContext`."""

    @abstractmethod
    def get_current_auth_context(self) -> AuthContext:
        """Return the active `AuthContext` for the current execution scope."""


class RequestScopedAuthContextProvider(AuthContextProvider):
    """Fail-closed provider resolving `AuthContext` solely from the active request scope."""

    def __init__(self, *, fallback: AuthContextProvider | None = None) -> None:
        self._fallback = fallback

    def get_current_auth_context(self) -> AuthContext:
        active = get_request_auth_context()
        if active is not None:
            return active
        if self._fallback is not None:
            return self._fallback.get_current_auth_context()
        raise AuthenticationRequiredError(
            "No authenticated request context is active."
        )


class StaticAuthContextProvider(AuthContextProvider):
    """AuthContextProvider returning an explicitly configured `AuthContext` (useful in unit tests)."""

    def __init__(self, context: AuthContext) -> None:
        self._context = context

    def get_current_auth_context(self) -> AuthContext:
        return self._context


class DevAuthContextProvider(AuthContextProvider):
    """Development-only AuthContext provider using fixed mock merchant test identities.

    Refuses to run if `APP_ENV` is set to `production`. Not used by protected HTTP chat routes.
    """

    def __init__(
        self,
        user_id: UUID = DEV_TEST_USER_ID,
        merchant_id: UUID = DEV_TEST_MERCHANT_ID,
        role: str = DEV_TEST_ROLE,
        permissions: list[str] | None = None,
    ) -> None:
        app_env = os.getenv("APP_ENV", "development").strip().lower()
        if app_env == "production":
            raise RuntimeError(
                "DevAuthContextProvider cannot be used when APP_ENV=production. "
                "Configure verified JWT authentication instead."
            )
        self._context = AuthContext(
            user_id=user_id,
            merchant_id=merchant_id,
            role=role,
            permissions=list(permissions) if permissions is not None else list(DEV_TEST_PERMISSIONS),
            is_development=True,
        )

    def get_current_auth_context(self) -> AuthContext:
        return self._context
