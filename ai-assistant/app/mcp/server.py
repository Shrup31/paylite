"""PayLite MCP Server registration and standalone transport entrypoint."""

import argparse
import logging
import sys

from mcp.server.mcpserver import MCPServer

from app.mcp.dependencies import MCPDependencies
from app.mcp.schemas import (
    CreateRefundResponse,
    GetBalanceResponse,
    ListRecentPaymentsResponse,
    PaymentStatusToolResponse,
    SearchPoliciesResponse,
)
from app.mcp.tools.create_refund import execute_create_refund
from app.mcp.tools.get_balance import execute_get_balance
from app.mcp.tools.get_payment_status import execute_get_payment_status
from app.mcp.tools.list_recent_payments import execute_list_recent_payments
from app.mcp.tools.search_policies import execute_search_policies

logger = logging.getLogger(__name__)

REGISTERED_TOOL_NAMES: tuple[str, ...] = (
    "search_policies",
    "get_payment_status",
    "list_recent_payments",
    "get_balance",
    "create_refund",
)


def create_mcp_server(
    deps: MCPDependencies | None = None,
    *,
    name: str = "PayLite AI Assistant",
) -> MCPServer:
    """Create and configure the PayLite MCPServer with the five authorized tools."""
    resolved_deps = deps or MCPDependencies()
    server = MCPServer(
        name=name,
        instructions=(
            "PayLite merchant AI assistant MCP server. Provides grounded policy search, "
            "merchant-scoped payment status/listing, authoritative ledger balance lookup, "
            "and two-step confirmed refund execution."
        ),
    )

    @server.tool(
        name="search_policies",
        description=(
            "Search all indexed knowledge base documents (including PayLite policies and any "
            "other uploaded or indexed reference documents across any domain) using the "
            "grounded RAG pipeline and return relevant passages or an answer with validated "
            "source citations."
        ),
    )
    def search_policies(query: str) -> SearchPoliciesResponse:
        """Answer a question using indexed knowledge base documents."""
        return execute_search_policies(query=query, deps=resolved_deps)

    @server.tool(
        name="get_payment_status",
        description=(
            "Retrieve the current status and details of a specific payment belonging to the "
            "authenticated merchant. Requires a payment UUID."
        ),
    )
    def get_payment_status(payment_id: str) -> PaymentStatusToolResponse:
        """Fetch status and masked details for a single payment owned by the current merchant."""
        return execute_get_payment_status(payment_id=payment_id, deps=resolved_deps)

    @server.tool(
        name="list_recent_payments",
        description=(
            "List recent payments belonging to the authenticated merchant, sorted newest first, "
            "with optional pagination (limit, offset) and payment status filtering."
        ),
    )
    def list_recent_payments(
        limit: int = 10,
        offset: int = 0,
        status: str | None = None,
    ) -> ListRecentPaymentsResponse:
        """List recent payments for the authenticated merchant."""
        return execute_list_recent_payments(
            limit=limit,
            offset=offset,
            status=status,
            deps=resolved_deps,
        )

    @server.tool(
        name="get_balance",
        description=(
            "Retrieve the authenticated merchant's authoritative available wallet balance "
            "from the PayLite ledger for the requested currency (default: INR)."
        ),
    )
    def get_balance(currency: str = "INR") -> GetBalanceResponse:
        """Fetch the authenticated merchant's authoritative ledger balance."""
        return execute_get_balance(currency=currency, deps=resolved_deps)

    @server.tool(
        name="create_refund",
        description=(
            "Initiate or confirm a refund for a captured or partially refunded payment owned "
            "by the authenticated merchant. Omit `amount` (or pass null) for a full refund of "
            "the entire remaining refundable amount, or provide `amount` for a specific partial refund. "
            "Step 1 (without confirmation_token) validates eligibility and returns "
            "CONFIRMATION_REQUIRED with a single-use confirmation_token. "
            "Step 2 (with confirmation_token) executes the refund after explicit user confirmation."
        ),
    )
    def create_refund(
        payment_id: str,
        amount: str | float | int | None = None,
        confirmation_token: str | None = None,
        reason: str | None = None,
    ) -> CreateRefundResponse:
        """Request or confirm a full or partial refund for a merchant payment."""
        return execute_create_refund(
            payment_id=payment_id,
            amount=amount,
            confirmation_token=confirmation_token,
            reason=reason,
            deps=resolved_deps,
        )

    logger.info(
        "Initialized PayLite MCP server '%s' with %d tools: %s",
        name,
        len(REGISTERED_TOOL_NAMES),
        ", ".join(REGISTERED_TOOL_NAMES),
    )
    return server


def main(argv: list[str] | None = None) -> int:
    """Run the PayLite MCP server as a standalone process (`stdio`, `streamable-http`, or `sse`)."""
    parser = argparse.ArgumentParser(description="Run the PayLite AI Assistant MCP server.")
    parser.add_argument(
        "--transport",
        choices=["stdio", "streamable-http", "sse"],
        default="stdio",
        help="MCP transport protocol to serve (default: stdio).",
    )
    parser.add_argument(
        "--log-level",
        choices=["DEBUG", "INFO", "WARNING", "ERROR"],
        default="INFO",
        help="Logging level (default: INFO).",
    )
    args = parser.parse_args(argv)

    logging.basicConfig(
        level=getattr(logging, args.log_level),
        format="%(asctime)s | %(levelname)-8s | %(name)s | %(message)s",
        stream=sys.stderr,
    )

    deps = MCPDependencies()
    server = create_mcp_server(deps=deps)
    logger.info("Starting PayLite MCP server using '%s' transport.", args.transport)
    try:
        server.run(transport=args.transport)
    finally:
        logger.info("Shutting down PayLite MCP server.")
        deps.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
