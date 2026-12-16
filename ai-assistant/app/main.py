"""FastAPI application entrypoint for PayLite AI Assistant."""

from contextlib import asynccontextmanager
import logging
from typing import AsyncIterator

from fastapi import Depends, FastAPI, HTTPException, Request

from app.auth.auth_context import AuthContext, StaticAuthContextProvider
from app.auth.jwt_handler import merchant_verifier

from app.agent.agent import PayLiteAgent
from app.agent.conversation_manager import InMemoryConversationManager
from app.api.chat import get_chat_service, router as chat_router
from app.api.rag import router as rag_router
from app.auth.auth_context import RequestScopedAuthContextProvider
from app.auth.jwt_handler import JWTConfigurationError, JWTVerifier
from app.clients.base import correlation_id_scope
from app.config.settings import Settings, get_settings
from app.llm.llm_client import OllamaClient
from app.mcp.client import MCPClientError, PayLiteMCPClient
from app.mcp.dependencies import MCPDependencies
from app.mcp.server import create_mcp_server
from app.rag.query_service import QueryService
from app.services.chat_service import ChatService

logger = logging.getLogger(__name__)


def create_app(
    settings: Settings | None = None,
    *,
    warmup: bool = True,
    query_service: QueryService | None = None,
    mcp_dependencies: MCPDependencies | None = None,
    chat_service: ChatService | None = None,
    jwt_verifier: JWTVerifier | None = None,
) -> FastAPI:
    """Construct and configure the PayLite AI Assistant FastAPI application."""
    resolved_settings = settings or get_settings()
    if mcp_dependencies is not None:
        deps = mcp_dependencies
        if not isinstance(deps.auth_provider, RequestScopedAuthContextProvider):
            deps.auth_provider = RequestScopedAuthContextProvider(fallback=deps.auth_provider)
    else:
        deps = MCPDependencies(
            settings=resolved_settings,
            query_service=query_service,
            auth_provider=RequestScopedAuthContextProvider(),
        )

    resolved_jwt_verifier = jwt_verifier
    if resolved_jwt_verifier is None:
        has_key_config = (
            resolved_settings.resolved_jwt_public_key_path is not None
            or resolved_settings.normalized_jwt_public_key_pem is not None
        )
        if has_key_config:
            resolved_jwt_verifier = JWTVerifier.from_settings(resolved_settings)
        elif (
            resolved_settings.app_env.strip().lower() == "production"
            or resolved_settings.require_jwt_on_startup
        ):
            raise JWTConfigurationError(
                "JWT authentication is required on startup, but neither JWT_PUBLIC_KEY_PATH "
                "nor JWT_PUBLIC_KEY is configured."
            )
        else:
            logger.warning(
                "JWT public key is not configured (set JWT_PUBLIC_KEY_PATH or JWT_PUBLIC_KEY); "
                "protected chat endpoints will return HTTP 503 until configured."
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

        mcp_client: PayLiteMCPClient | None = None
        owned_llm_client: OllamaClient | None = None
        resolved_chat_service = chat_service
        if resolved_chat_service is None:
            mcp_client = PayLiteMCPClient.from_settings(
                resolved_settings,
                server=mcp_server,
            )
            conv_manager = InMemoryConversationManager(
                history_limit=resolved_settings.chat_history_limit,
            )
            llm_client = getattr(service, "llm_client", None)
            if llm_client is None:
                owned_llm_client = OllamaClient(
                    base_url=resolved_settings.ollama_base_url,
                    model=resolved_settings.ollama_model,
                    timeout=resolved_settings.ollama_timeout,
                    num_ctx=resolved_settings.ollama_num_ctx,
                    keep_alive=resolved_settings.ollama_keep_alive,
                )
                llm_client = owned_llm_client
            agent = PayLiteAgent(
                llm_client=llm_client,
                mcp_client=mcp_client,
                conversation_manager=conv_manager,
                max_tool_calls=resolved_settings.agent_max_tool_calls,
                max_history_messages=resolved_settings.agent_max_history_messages,
            )
            resolved_chat_service = ChatService(
                agent=agent,
                conversation_manager=conv_manager,
                auth_provider=deps.auth_provider,
            )

        application.state.settings = resolved_settings
        application.state.jwt_verifier = resolved_jwt_verifier
        application.state.query_service = service
        application.state.mcp_dependencies = deps
        application.state.mcp_server = mcp_server
        application.state.mcp_client = mcp_client
        application.state.chat_service = resolved_chat_service

        logger.info(
            "%s initialized with RAG, MCP, and Chat endpoints.",
            resolved_settings.app_name,
        )
        async with mcp_server.session_manager.run():
            if mcp_client is not None:
                try:
                    await mcp_client.connect()
                except MCPClientError as exc:
                    logger.warning("Initial MCP client connection failed: %s", exc)
            try:
                yield
            finally:
                logger.info("Shutting down %s.", resolved_settings.app_name)
                if mcp_client is not None:
                    await mcp_client.close()
                if owned_llm_client is not None:
                    owned_llm_client.close()
                if mcp_dependencies is None:
                    deps.close()

    application = FastAPI(
        title=resolved_settings.app_name,
        debug=resolved_settings.debug,
        lifespan=lifespan,
    )
    application.state.settings = resolved_settings
    application.state.jwt_verifier = resolved_jwt_verifier

    @application.middleware("http")
    async def correlation_id_middleware(request: Request, call_next):
        """Preserve or generate `X-Correlation-Id` per request and echo it in response headers."""
        with correlation_id_scope(request.headers.get("X-Correlation-Id")) as corr_id:
            response = await call_next(request)
            response.headers["X-Correlation-Id"] = corr_id
            return response

    @application.get("/health", tags=["Health"])
    def health() -> dict[str, str]:
        """Lightweight liveness check endpoint."""
        return {"status": "ok", "service": resolved_settings.app_name}

    if resolved_settings.paylite_jwt_public_key_location:
        verify = merchant_verifier(resolved_settings)
        if resolved_settings.mcp_transport != "in_memory":
            raise ValueError("Authenticated chat requires in-memory MCP.")

        def merchant_chat(request: Request, auth: AuthContext = Depends(verify)) -> ChatService:
            # Bind identity to this turn's tools, never to the shared MCP session.
            shared = request.app.state.chat_service
            provider = StaticAuthContextProvider(auth)
            scoped = MCPDependencies(
                settings=resolved_settings, auth_provider=provider,
                query_service=request.app.state.query_service,
                payment_client=deps.payment_client, ledger_client=deps.ledger_client,
                confirmation_service=deps.confirmation_service,
            )
            client = PayLiteMCPClient.from_settings(
                resolved_settings, server=create_mcp_server(deps=scoped)
            )
            agent = PayLiteAgent(
                llm_client=shared.agent.llm_client, mcp_client=client,
                conversation_manager=shared.conversation_manager,
                max_tool_calls=resolved_settings.agent_max_tool_calls,
                max_history_messages=resolved_settings.agent_max_history_messages,
            )
            return ChatService(agent=agent, conversation_manager=shared.conversation_manager,
                               auth_provider=provider)

        application.dependency_overrides[get_chat_service] = merchant_chat
        application.include_router(rag_router, dependencies=[Depends(verify)])
        application.include_router(chat_router)
    else:
        def demo_only(request: Request) -> None:
            if request.headers.get("Authorization"):
                raise HTTPException(503, "Configure the assistant's Merchant Access public key.")

        application.include_router(rag_router, dependencies=[Depends(demo_only)])
        application.mount("/mcp", mcp_http_app)
        application.include_router(chat_router, dependencies=[Depends(demo_only)])
    return application


app = create_app()
