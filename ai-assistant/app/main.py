"""FastAPI application entrypoint for PayLite AI Assistant."""

from contextlib import asynccontextmanager
import logging
from typing import AsyncIterator

from fastapi import FastAPI

from app.api.rag import router as rag_router
from app.config.settings import Settings, get_settings
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.rag.query_service import QueryService

logger = logging.getLogger(__name__)


def create_app(
    settings: Settings | None = None,
    *,
    warmup: bool = True,
    query_service: QueryService | None = None,
    mcp_dependencies: MCPDependencies | None = None,
) -> FastAPI:
    """Construct and configure the PayLite AI Assistant FastAPI application."""
    resolved_settings = settings or get_settings()
    deps = mcp_dependencies or MCPDependencies(
        settings=resolved_settings,
        query_service=query_service,
    )
    mcp_server = create_mcp_server(deps=deps)
    mcp_http_app = mcp_server.streamable_http_app(
        streamable_http_path="/",
        json_response=True,
        stateless_http=True,
    )

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        service = query_service or deps.get_query_service()
        if warmup and query_service is None:
            service.warmup()
        application.state.query_service = service
        application.state.mcp_dependencies = deps
        application.state.mcp_server = mcp_server
        logger.info("%s initialized with RAG and MCP endpoints.", resolved_settings.app_name)
        async with mcp_server.session_manager.run():
            try:
                yield
            finally:
                logger.info("Shutting down %s.", resolved_settings.app_name)
                if mcp_dependencies is None:
                    deps.close()

    application = FastAPI(
        title=resolved_settings.app_name,
        debug=resolved_settings.debug,
        lifespan=lifespan,
    )

    @application.get("/health", tags=["Health"])
    def health() -> dict[str, str]:
        """Lightweight liveness check endpoint."""
        return {"status": "ok", "service": resolved_settings.app_name}

    application.include_router(rag_router)
    application.mount("/mcp", mcp_http_app)
    return application


app = create_app()
