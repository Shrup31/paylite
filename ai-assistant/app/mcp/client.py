"""Async MCP Client connecting to the PayLite MCP Server via configured transport."""

from abc import ABC, abstractmethod
import asyncio
from contextlib import AsyncExitStack
import json
import logging
import os
from pathlib import Path
import shlex
import sys
from typing import Any, Literal

from mcp.client import Client
from mcp.client.stdio import StdioServerParameters
from mcp.server.mcpserver import MCPServer
from mcp.shared.exceptions import MCPError
from pydantic import BaseModel, Field

from app.config.settings import BASE_DIR, Settings

logger = logging.getLogger(__name__)

_FORBIDDEN_IDENTITY_KEYS = frozenset({"merchant_id", "user_id", "role", "permissions"})


class MCPClientError(Exception):
    """Base exception for MCP client connection, discovery, and invocation errors."""


class MCPConnectionError(MCPClientError):
    """Raised when the MCP client cannot connect to the configured MCP server."""


class MCPToolDiscoveryError(MCPClientError):
    """Raised when discovering registered tools from the MCP server fails."""


class MCPUnknownToolError(MCPClientError):
    """Raised when attempting to invoke a tool not registered on the MCP server."""


class MCPToolExecutionError(MCPClientError):
    """Raised when an MCP tool call fails at the protocol or transport level."""


class DiscoveredTool(BaseModel):
    """Metadata and input schema for a tool discovered from the MCP server."""

    name: str
    description: str = ""
    input_schema: dict[str, Any] = Field(default_factory=dict)


class MCPToolExecutionResult(BaseModel):
    """Normalized structured output returned by an MCP tool invocation."""

    tool_name: str
    success: bool
    data: dict[str, Any] = Field(default_factory=dict)
    error_code: str | None = None
    message: str | None = None
    raw_text: str = ""


class MCPClientInterface(ABC):
    """Abstract interface for MCP server discovery and tool invocation."""

    @abstractmethod
    async def connect(self) -> None:
        """Open a persistent MCP client session."""

    @abstractmethod
    async def close(self) -> None:
        """Close the active MCP client session and clean up transport resources."""

    @abstractmethod
    async def list_tools(self, *, refresh: bool = False) -> list[DiscoveredTool]:
        """Discover registered tools from the connected MCP server."""

    @abstractmethod
    async def call_tool(
        self,
        name: str,
        arguments: dict[str, Any] | None = None,
    ) -> MCPToolExecutionResult:
        """Invoke a discovered MCP tool with validated arguments."""


class PayLiteMCPClient(MCPClientInterface):
    """Official MCP Python SDK client supporting `in_memory`, `stdio`, and `streamable-http`."""

    def __init__(
        self,
        *,
        transport: Literal["in_memory", "stdio", "streamable-http"] = "in_memory",
        server: MCPServer | None = None,
        server_command: str = "",
        server_url: str = "http://127.0.0.1:8000/mcp/",
        timeout: float = 30.0,
        cwd: Path | None = None,
    ) -> None:
        self.transport = transport
        self._server = server
        self.server_command = server_command
        self.server_url = server_url
        self.timeout = timeout
        self.cwd = cwd or BASE_DIR

        self._exit_stack: AsyncExitStack | None = None
        self._client: Client | None = None
        self._connect_lock = asyncio.Lock()
        self._discovered_tools: dict[str, DiscoveredTool] = {}

    @classmethod
    def from_settings(
        cls,
        settings: Settings,
        *,
        server: MCPServer | None = None,
    ) -> "PayLiteMCPClient":
        """Construct a `PayLiteMCPClient` from centralized `Settings`."""
        return cls(
            transport=settings.mcp_transport,
            server=server,
            server_command=settings.mcp_server_command,
            server_url=settings.mcp_server_url,
            timeout=settings.mcp_timeout,
        )

    async def __aenter__(self) -> "PayLiteMCPClient":
        await self.connect()
        return self

    async def __aexit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        await self.close()

    def _build_target(self) -> MCPServer | StdioServerParameters | str:
        """Build the transport target consumed by `mcp.client.Client`."""
        if self.transport == "in_memory":
            if self._server is None:
                raise MCPConnectionError(
                    "In-memory MCP transport requires an MCPServer instance."
                )
            return self._server

        if self.transport == "stdio":
            if self.server_command.strip():
                parts = [p.strip("\"'") for p in shlex.split(self.server_command, posix=False)]
                command, args = parts[0], parts[1:]
            else:
                command = sys.executable
                args = ["-m", "app.mcp.server", "--transport", "stdio"]

            env = dict(os.environ)
            env.setdefault("PYTHONUNBUFFERED", "1")
            return StdioServerParameters(
                command=command,
                args=args,
                cwd=str(self.cwd),
                env=env,
            )

        if self.transport == "streamable-http":
            if not self.server_url or not self.server_url.strip():
                raise MCPConnectionError("MCP_SERVER_URL must be configured for streamable-http.")
            return self.server_url.strip()

        raise MCPConnectionError(f"Unsupported MCP transport: '{self.transport}'.")

    async def connect(self) -> None:
        """Establish and initialize an MCP client session if not already open."""
        async with self._connect_lock:
            if self._client is not None:
                return

            target = self._build_target()
            stack = AsyncExitStack()
            try:
                client = Client(target, read_timeout_seconds=self.timeout)
                entered = await stack.enter_async_context(client)
                self._exit_stack = stack
                self._client = entered
                logger.info(
                    "Connected PayLiteMCPClient using '%s' transport.",
                    self.transport,
                )
            except Exception as exc:
                await stack.aclose()
                self._exit_stack = None
                self._client = None
                logger.error(
                    "Failed to connect PayLiteMCPClient (%s): %s",
                    self.transport,
                    exc,
                )
                raise MCPConnectionError(
                    f"Unable to connect to PayLite MCP server ({self.transport})."
                ) from exc

    async def close(self) -> None:
        """Close the active MCP session and clear cached discoveries."""
        async with self._connect_lock:
            stack = self._exit_stack
            self._exit_stack = None
            self._client = None
            self._discovered_tools = {}
            if stack is not None:
                try:
                    await stack.aclose()
                except Exception as exc:
                    logger.warning("Error closing PayLiteMCPClient session: %s", exc)
                logger.info("Closed PayLiteMCPClient (%s) session.", self.transport)

    async def list_tools(self, *, refresh: bool = False) -> list[DiscoveredTool]:
        """Discover available tools dynamically from the MCP server."""
        if self._discovered_tools and not refresh:
            return list(self._discovered_tools.values())

        try:
            if self._client is not None:
                result = await self._client.list_tools(
                    cache_mode="refresh" if refresh else "use"
                )
            else:
                target = self._build_target()
                async with Client(target, read_timeout_seconds=self.timeout) as scoped:
                    result = await scoped.list_tools(
                        cache_mode="refresh" if refresh else "use"
                    )
        except MCPConnectionError:
            raise
        except (MCPError, TimeoutError, ConnectionError, OSError) as exc:
            logger.error("MCP tool discovery failed: %s", exc)
            if self._client is None and self.transport == "streamable-http":
                raise MCPConnectionError(
                    f"Unable to connect to PayLite MCP server ({self.transport})."
                ) from exc
            raise MCPToolDiscoveryError("Failed to discover tools from the MCP server.") from exc
        except Exception as exc:
            logger.error("Unexpected MCP tool discovery error: %s", exc)
            if self._client is None and self.transport == "streamable-http":
                raise MCPConnectionError(
                    f"Unable to connect to PayLite MCP server ({self.transport})."
                ) from exc
            raise MCPToolDiscoveryError("Failed to discover tools from the MCP server.") from exc

        discovered: dict[str, DiscoveredTool] = {}
        for tool in result.tools:
            discovered[tool.name] = DiscoveredTool(
                name=tool.name,
                description=tool.description or "",
                input_schema=dict(tool.input_schema or {}),
            )

        self._discovered_tools = discovered
        logger.debug(
            "Discovered %d MCP tool(s): %s",
            len(discovered),
            ", ".join(discovered.keys()),
        )
        return list(discovered.values())

    async def call_tool(
        self,
        name: str,
        arguments: dict[str, Any] | None = None,
    ) -> MCPToolExecutionResult:
        """Validate tool registration and invoke an MCP tool on the server."""
        if not self._discovered_tools:
            await self.list_tools()

        if name not in self._discovered_tools:
            raise MCPUnknownToolError(
                f"Tool '{name}' is not registered on the PayLite MCP server."
            )

        clean_args = dict(arguments or {})
        forbidden_present = _FORBIDDEN_IDENTITY_KEYS.intersection(clean_args.keys())
        if forbidden_present:
            raise MCPToolExecutionError(
                f"Identity fields {sorted(forbidden_present)} cannot be supplied as MCP tool arguments."
            )

        try:
            if self._client is not None:
                call_result = await self._client.call_tool(
                    name,
                    clean_args,
                    read_timeout_seconds=self.timeout,
                )
            else:
                target = self._build_target()
                async with Client(target, read_timeout_seconds=self.timeout) as scoped:
                    call_result = await scoped.call_tool(
                        name,
                        clean_args,
                        read_timeout_seconds=self.timeout,
                    )
        except (MCPError, TimeoutError, ConnectionError, OSError) as exc:
            logger.error("MCP call_tool '%s' failed: %s", name, exc)
            raise MCPToolExecutionError(
                f"MCP tool '{name}' invocation failed: {exc}"
            ) from exc
        except Exception as exc:
            logger.error("Unexpected MCP call_tool '%s' failure: %s", name, exc)
            raise MCPToolExecutionError(
                f"MCP tool '{name}' execution encountered an unexpected error."
            ) from exc

        return self._parse_call_result(name, call_result)

    @staticmethod
    def _parse_call_result(tool_name: str, call_result: Any) -> MCPToolExecutionResult:
        """Parse an MCP `CallToolResult` into a normalized `MCPToolExecutionResult`."""
        raw_text = ""
        if getattr(call_result, "content", None):
            first = call_result.content[0]
            raw_text = getattr(first, "text", "") or ""

        payload: dict[str, Any] = {}
        structured = getattr(call_result, "structured_content", None)
        if isinstance(structured, dict):
            payload = dict(structured)
        elif raw_text:
            try:
                parsed = json.loads(raw_text)
                if isinstance(parsed, dict):
                    payload = parsed
            except ValueError:
                payload = {}

        if getattr(call_result, "is_error", False):
            return MCPToolExecutionResult(
                tool_name=tool_name,
                success=False,
                data=payload,
                error_code=payload.get("error_code") or "MCP_TOOL_ERROR",
                message=payload.get("message") or raw_text or "Tool execution failed.",
                raw_text=raw_text,
            )

        success = bool(payload.get("success", True)) if payload else True
        return MCPToolExecutionResult(
            tool_name=tool_name,
            success=success,
            data=payload,
            error_code=payload.get("error_code"),
            message=payload.get("message"),
            raw_text=raw_text,
        )
