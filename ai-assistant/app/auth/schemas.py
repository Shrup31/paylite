"""Authenticated user schema aligned with Module 1 (Merchant Access) JWT claims."""

from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field

from app.auth.auth_context import AuthContext, PermissionDeniedError

SUPPORTED_ROLES: frozenset[str] = frozenset(
    {"PLATFORM_ADMIN", "MERCHANT_ADMIN", "MERCHANT_STAFF"}
)

RoleName = Literal["PLATFORM_ADMIN", "MERCHANT_ADMIN", "MERCHANT_STAFF"]


class AuthenticatedUser(BaseModel):
    """Verified identity extracted from a Module 1 RS256 access JWT."""

    user_id: UUID = Field(..., alias="userId")
    merchant_id: UUID | None = Field(default=None, alias="merchantId")
    role: RoleName
    permissions: list[str] = Field(default_factory=list)

    model_config = ConfigDict(populate_by_name=True, frozen=True)

    def has_permission(self, permission: str) -> bool:
        """Return True if the verified user holds the exact case-sensitive permission."""
        return permission in self.permissions

    def require_permission(self, permission: str) -> None:
        """Raise `PermissionDeniedError` (HTTP 403) when `permission` is missing."""
        if not self.has_permission(permission):
            raise PermissionDeniedError(permission)

    def is_platform_admin(self) -> bool:
        """Return True when the verified role is `PLATFORM_ADMIN`."""
        return self.role == "PLATFORM_ADMIN"

    def to_auth_context(self, *, access_token: str | None = None) -> AuthContext:
        """Convert to request-scoped `AuthContext` for agent, MCP, and client execution."""
        return AuthContext(
            user_id=self.user_id,
            merchant_id=self.merchant_id,
            role=self.role,
            permissions=list(self.permissions),
            is_development=False,
            access_token=access_token,
        )

