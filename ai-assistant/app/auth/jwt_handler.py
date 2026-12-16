"""Merchant Access verification for the assistant HTTP API."""

from pathlib import Path
from urllib.parse import unquote, urlparse
from uuid import UUID

import jwt
from cryptography.hazmat.primitives.serialization import load_pem_public_key
from fastapi import HTTPException, Request

from app.auth.auth_context import AuthContext
from app.config.settings import Settings


def merchant_verifier(settings: Settings):
    location = settings.paylite_jwt_public_key_location
    path = unquote(urlparse(location).path) if location.startswith("file:") else location
    key = load_pem_public_key(Path(path).read_bytes())

    def verify(request: Request) -> AuthContext:
        scheme, _, token = request.headers.get("Authorization", "").partition(" ")
        if scheme.lower() != "bearer" or not token:
            raise HTTPException(401, "Merchant sign-in required.")
        try:
            claims = jwt.decode(
                token, key, algorithms=["RS256"], issuer=settings.paylite_jwt_issuer,
                audience=settings.paylite_jwt_audience,
                options={"require": ["iat", "exp", "userId", "role", "permissions"]},
            )
            permissions = claims["permissions"]
            if not isinstance(permissions, list) or not all(isinstance(p, str) for p in permissions):
                raise ValueError("Invalid permissions")
            if (claims["role"] not in ("MERCHANT_ADMIN", "MERCHANT_STAFF")
                    or "ASSISTANT_USE" not in permissions or not claims.get("merchantId")):
                raise HTTPException(403, "Merchant assistant access required.")
            grants = ["POLICY_READ"]
            if "LEDGER_READ" in permissions:
                grants.append("BALANCE_READ")
            grants.extend(p for p in ("PAYMENT_READ", "REFUND_CREATE") if p in permissions)
            return AuthContext(
                user_id=UUID(str(claims["userId"])), merchant_id=UUID(str(claims["merchantId"])),
                role=claims["role"], permissions=grants, is_development=False,
            )
        except (jwt.InvalidTokenError, ValueError, TypeError) as exc:
            raise HTTPException(401, "Invalid or expired access token.") from exc

    return verify
