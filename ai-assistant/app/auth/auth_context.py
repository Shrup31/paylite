"""Development-only AuthContext provider for PayLite MCP tools (NO JWT verification).

WARNING: This module supplies fixed test merchant identities for local development and
testing only. It must be replaced with a verified JWT claims provider before production use.
"""

from abc import ABC, abstractmethod
import os
from uuid import UUID

from pydantic import BaseModel, Field

from app.clients.base import MerchantContext
from app.clients.exceptions import PayLiteClientError

# Fixed development identity aligned with paylite/tools/mock_*.json (Merchant 1).
DEV_TEST_USER_ID = UUID("99999999-9999-4999-8999-999999999901")
DEV_TEST_MERCHANT_ID = UUID("11111111-1111-4111-8111-111111111111")
DEV_TEST_ROLE = "MERCHANT_ADMIN"
DEV_TEST_PERMISSIONS = [
    "POLICY_READ",
    "PAYMENT_READ",
    "BALANCE_READ",
    "REFUND_CREATE",
]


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


class AuthContext(BaseModel):
    """Authenticated merchant identity context supplied to MCP tools."""

    user_id: UUID
    merchant_id: UUID
    role: str = "MERCHANT_ADMIN"
    permissions: list[str] = Field(default_factory=list)
    is_development: bool = True

    def has_permission(self, permission: str) -> bool:
        """Return True if the identity holds the given case-sensitive permission."""
        return permission in self.permissions

    def require_permission(self, permission: str) -> None:
        """Raise `PermissionDeniedError` if `permission` is missing."""
        if not self.has_permission(permission):
            raise PermissionDeniedError(permission)

    def to_merchant_context(self) -> MerchantContext:
        """Convert to `MerchantContext` expected by `app.clients`."""
        return MerchantContext(
            userId=self.user_id,
            merchantId=self.merchant_id,
            role=self.role,
            permissions=list(self.permissions),
        )


class AuthContextProvider(ABC):
    """Replaceable interface for resolving the current caller's `AuthContext`."""

    @abstractmethod
    def get_current_auth_context(self) -> AuthContext:
        """Return the active `AuthContext` for the current tool invocation."""


class StaticAuthContextProvider(AuthContextProvider):
    """AuthContextProvider returning an explicitly configured `AuthContext` (useful in tests)."""

    def __init__(self, context: AuthContext) -> None:
        self._context = context

    def get_current_auth_context(self) -> AuthContext:
        return self._context


class DevAuthContextProvider(AuthContextProvider):
    """Development-only AuthContext provider using fixed mock merchant test identities.

    Refuses to run if `APP_ENV` is set to `production`.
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
                "Configure a verified JWT AuthContextProvider instead."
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
