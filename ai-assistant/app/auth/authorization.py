"""Permission-based authorization and merchant scope enforcement for PayLite Module 5."""

from uuid import UUID

from app.auth.auth_context import (
    AuthContext,
    MerchantScopeError,
    PermissionDeniedError,
)
from app.auth.schemas import AuthenticatedUser

PERM_ASSISTANT_USE = "ASSISTANT_USE"
PERM_PAYMENT_READ = "PAYMENT_READ"
PERM_LEDGER_READ = "LEDGER_READ"
PERM_REFUND_CREATE = "REFUND_CREATE"

# Authoritative mapping of PayLite MCP tools to Module 1 seeded permissions.
TOOL_REQUIRED_PERMISSIONS: dict[str, str | None] = {
    "search_policies": None,
    "get_payment_status": PERM_PAYMENT_READ,
    "list_recent_payments": PERM_PAYMENT_READ,
    "get_balance": PERM_LEDGER_READ,
    "create_refund": PERM_REFUND_CREATE,
}

MERCHANT_SCOPED_TOOLS: frozenset[str] = frozenset(
    {
        "get_payment_status",
        "list_recent_payments",
        "get_balance",
        "create_refund",
    }
)


def require_permission(
    user: AuthenticatedUser | AuthContext,
    permission: str,
) -> None:
    """Enforce that `user` holds the exact case-sensitive `permission` grant."""
    if not permission or not isinstance(permission, str):
        raise ValueError("Permission name must be a non-empty string.")
    if permission not in user.permissions:
        raise PermissionDeniedError(permission)


def require_merchant_scope(user: AuthenticatedUser | AuthContext) -> UUID:
    """Enforce that `user` holds a non-null merchant UUID (denying null PLATFORM_ADMIN scope)."""
    if user.merchant_id is None:
        raise MerchantScopeError(
            "Authenticated identity does not have an authorized merchant scope for this operation."
        )
    return user.merchant_id


def authorize_tool_execution(
    user: AuthenticatedUser | AuthContext,
    tool_name: str,
) -> None:
    """Validate permission and merchant scope required to invoke `tool_name`."""
    required_perm = TOOL_REQUIRED_PERMISSIONS.get(tool_name)
    if required_perm is not None:
        require_permission(user, required_perm)
    if tool_name in MERCHANT_SCOPED_TOOLS:
        require_merchant_scope(user)
