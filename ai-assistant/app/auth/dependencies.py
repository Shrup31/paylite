"""FastAPI authentication dependencies extracting and verifying Module 1 Bearer JWTs."""

import logging

from fastapi import Depends, HTTPException, Request, status

from app.auth.auth_context import AuthContext, DevAuthContextProvider
from app.auth.jwt_handler import (
    JWTAuthenticationError,
    JWTConfigurationError,
    JWTVerifier,
)
from app.auth.schemas import AuthenticatedUser
from app.config.settings import get_settings

logger = logging.getLogger(__name__)

_WWW_AUTH_HEADERS = {"WWW-Authenticate": "Bearer"}


def _unauthorized(detail: str = "Invalid or missing authentication credentials.") -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail=detail,
        headers=_WWW_AUTH_HEADERS,
    )


def extract_bearer_token(authorization: str | None) -> str:
    """Extract a Bearer JWT from the HTTP Authorization header or raise HTTP 401."""
    if not authorization or not isinstance(authorization, str):
        raise _unauthorized("Authentication credentials were not provided.")
    parts = authorization.strip().split()
    if len(parts) != 2 or parts[0].lower() != "bearer" or not parts[1]:
        raise _unauthorized("Authorization header must use Bearer token authentication.")
    return parts[1]


def get_jwt_verifier(request: Request) -> JWTVerifier:
    """Resolve the configured `JWTVerifier` from app state or settings, failing closed."""
    verifier = getattr(request.app.state, "jwt_verifier", None)
    if verifier is not None:
        return verifier

    settings = getattr(request.app.state, "settings", None) or get_settings()
    try:
        verifier = JWTVerifier.from_settings(settings)
    except JWTConfigurationError as exc:
        logger.error("JWT verifier configuration error: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Authentication service is misconfigured or unavailable.",
        ) from exc

    request.app.state.jwt_verifier = verifier
    return verifier


def get_bearer_token(request: Request) -> str:
    """FastAPI dependency validating Bearer header presence and syntax."""
    return extract_bearer_token(request.headers.get("Authorization"))


def get_current_user(
    request: Request,
    token: str = Depends(get_bearer_token),
) -> AuthenticatedUser:
    """Verify the Bearer access JWT using Module 1's RSA public key and return `AuthenticatedUser`."""
    verifier = get_jwt_verifier(request)
    try:
        user = verifier.verify_access_token(token)
    except JWTAuthenticationError as exc:
        raise _unauthorized(exc.detail) from exc

    request.state.auth_context = user.to_auth_context(access_token=token)
    return user


def get_current_auth_context(request: Request) -> AuthContext:
    """Return request-scoped `AuthContext` using verified JWT in REST/JWT mode or `DevAuthContextProvider` in local mock mode."""
    existing = getattr(request.state, "auth_context", None)
    if isinstance(existing, AuthContext):
        return existing

    settings = getattr(request.app.state, "settings", None) or get_settings()
    if settings.is_dev_mock_auth_enabled:
        provider = getattr(request.app.state, "dev_auth_provider", None)
        if not isinstance(provider, DevAuthContextProvider):
            provider = DevAuthContextProvider()
            request.app.state.dev_auth_provider = provider
        dev_ctx = provider.get_current_auth_context()
        request.state.auth_context = dev_ctx
        return dev_ctx

    token = get_bearer_token(request)
    current_user = get_current_user(request, token=token)
    ctx = getattr(request.state, "auth_context", None)
    if isinstance(ctx, AuthContext):
        return ctx
    return current_user.to_auth_context(access_token=token)

