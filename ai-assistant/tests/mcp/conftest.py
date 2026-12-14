"""Shared fixtures for PayLite MCP unit and integration tests."""

from pathlib import Path
import shutil

import pytest

from app.auth.auth_context import StaticAuthContextProvider
from app.clients.ledger_client import MockLedgerClient
from app.clients.payment_client import MockPaymentClient
from app.config.settings import Settings
from app.mcp.confirmation import InMemoryRefundConfirmationService
from app.mcp.dependencies import MCPDependencies
from tests.mcp_helpers import MERCHANT_1_ID, StubQueryService, make_auth_context

ROOT_TOOLS = Path(__file__).resolve().parents[3] / "tools"


@pytest.fixture()
def temp_tools_dir(tmp_path: Path) -> Path:
    """Copy root `tools/` mock JSON files into `tmp_path` so originals stay untouched."""
    tools_copy = tmp_path / "tools"
    tools_copy.mkdir(parents=True, exist_ok=True)
    for name in ("mock_payments.json", "mock_ledger.json", "mock_invoices.json"):
        shutil.copy2(ROOT_TOOLS / name, tools_copy / name)
    return tools_copy


@pytest.fixture()
def mcp_deps(temp_tools_dir: Path) -> MCPDependencies:
    """Build `MCPDependencies` wired to real mock clients on temporary data copies."""
    settings = Settings(mock_data_dir=temp_tools_dir)
    return MCPDependencies(
        settings=settings,
        query_service=StubQueryService(),
        payment_client=MockPaymentClient(temp_tools_dir / "mock_payments.json"),
        ledger_client=MockLedgerClient(temp_tools_dir / "mock_ledger.json"),
        auth_provider=StaticAuthContextProvider(make_auth_context(MERCHANT_1_ID)),
        confirmation_service=InMemoryRefundConfirmationService(ttl_seconds=300),
    )
