"""FastAPI application entrypoint for PayLite AI Assistant."""

from contextlib import asynccontextmanager
import logging
from typing import AsyncIterator

from fastapi import FastAPI

from app.api.rag import router as rag_router
from app.config.settings import Settings, get_settings
from app.rag.query_service import QueryService

logger = logging.getLogger(__name__)


def create_app(
    settings: Settings | None = None,
    *,
    warmup: bool = True,
    query_service: QueryService | None = None,
) -> FastAPI:
    """Construct and configure the PayLite AI Assistant FastAPI application."""
    resolved_settings = settings or get_settings()

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        service = query_service or QueryService(settings=resolved_settings)
        if warmup and query_service is None:
            service.warmup()
        application.state.query_service = service
        logger.info("%s initialized and ready.", resolved_settings.app_name)
        try:
            yield
        finally:
            if query_service is None:
                service.close()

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
    return application


app = create_app()
