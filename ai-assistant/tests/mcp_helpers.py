"""Shared test helpers and stubs for PayLite MCP tests."""

from uuid import UUID

from app.auth.auth_context import DEV_TEST_PERMISSIONS, AuthContext

MERCHANT_1_ID = UUID("11111111-1111-4111-8111-111111111111")
MERCHANT_2_ID = UUID("22222222-2222-4222-8222-222222222222")
MERCHANT_3_ID = UUID("33333333-3333-4333-8333-333333333333")


def make_auth_context(
    merchant_id: UUID = MERCHANT_1_ID,
    permissions: list[str] | None = None,
) -> AuthContext:
    """Create a development AuthContext for MCP unit and isolation tests."""
    return AuthContext(
        user_id=UUID("99999999-9999-4999-8999-999999999901"),
        merchant_id=merchant_id,
        role="MERCHANT_ADMIN",
        permissions=list(permissions) if permissions is not None else list(DEV_TEST_PERMISSIONS),
        is_development=True,
    )


class StubQueryService:
    """Configurable QueryService stub for MCP search_policies tests."""

    def __init__(self, response=None, exc: Exception | None = None) -> None:
        self._response = response
        self._exc = exc
        self.calls: list[str] = []

    def query(self, question: str):
        self.calls.append(question)
        if self._exc is not None:
            raise self._exc
        return self._response

    def close(self) -> None:
        pass
