"""Structured error hierarchy and safe error sanitization for PayLite MCP tools."""

from app.auth.auth_context import PermissionDeniedError
from app.clients.exceptions import PayLiteClientError


class MCPToolError(Exception):
    """Base domain error raised within MCP tool and confirmation workflows."""

    def __init__(self, message: str, *, error_code: str = "MCP_TOOL_ERROR") -> None:
        super().__init__(message)
        self.message = message
        self.error_code = error_code


class InvalidConfirmationTokenError(MCPToolError):
    """Raised when a refund confirmation token does not exist or is malformed."""

    def __init__(self, message: str = "Invalid or unrecognized confirmation token.") -> None:
        super().__init__(message, error_code="INVALID_CONFIRMATION_TOKEN")


class ConfirmationTokenExpiredError(MCPToolError):
    """Raised when a refund confirmation token has expired."""

    def __init__(
        self,
        message: str = "Confirmation token has expired. Please request a new refund confirmation.",
    ) -> None:
        super().__init__(message, error_code="CONFIRMATION_TOKEN_EXPIRED")


class ConfirmationTokenUsedError(MCPToolError):
    """Raised when a single-use refund confirmation token has already been consumed."""

    def __init__(
        self,
        message: str = "Confirmation token has already been used.",
    ) -> None:
        super().__init__(message, error_code="CONFIRMATION_TOKEN_ALREADY_USED")


class ConfirmationMismatchError(MCPToolError):
    """Raised when confirmation parameters do not match the bound token."""

    def __init__(self, message: str) -> None:
        super().__init__(message, error_code="CONFIRMATION_MISMATCH")


class InvalidToolInputError(MCPToolError):
    """Raised when MCP tool arguments fail validation."""

    def __init__(self, message: str) -> None:
        super().__init__(message, error_code="INVALID_INPUT")


def sanitize_client_error(exc: PayLiteClientError) -> tuple[str, str]:
    """Extract safe `(error_code, message)` from a `PayLiteClientError` without leaking paths or URLs."""
    if exc.code == "MOCK_DATA_ERROR":
        return exc.code, "Backend data service is temporarily unavailable."
    if exc.code == "DOWNSTREAM_UNAVAILABLE":
        return exc.code, "Downstream PayLite service is temporarily unavailable."
    if exc.code == "DOWNSTREAM_TIMEOUT":
        return exc.code, "Downstream PayLite service request timed out. Please try again."
    if exc.code == "DOWNSTREAM_INVALID_RESPONSE":
        return exc.code, "Downstream PayLite service returned an unexpected response."
    return exc.code, exc.detail
