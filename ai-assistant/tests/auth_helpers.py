"""Ephemeral RSA keypair and synthetic Module 1 JWT helpers for automated tests."""

import base64
from dataclasses import dataclass
import json
from pathlib import Path
import time
from typing import Any
from uuid import UUID

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
import jwt

from app.auth.auth_context import DEV_TEST_PERMISSIONS, DEV_TEST_USER_ID

DEFAULT_ISSUER = "paylite-merchant-access"
DEFAULT_AUDIENCE = "paylite-api"


@dataclass(frozen=True)
class RSAKeyPair:
    """In-memory ephemeral RSA keypair used exclusively in automated tests."""

    private_key: rsa.RSAPrivateKey
    public_key: rsa.RSAPublicKey
    public_pem: str


def generate_rsa_keypair(key_size: int = 2048) -> RSAKeyPair:
    """Generate a fresh ephemeral RSA keypair for isolated unit/integration tests."""
    private_key = rsa.generate_private_key(public_exponent=65537, key_size=key_size)
    public_key = private_key.public_key()
    public_pem = public_key.public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    ).decode("utf-8")
    return RSAKeyPair(
        private_key=private_key,
        public_key=public_key,
        public_pem=public_pem,
    )


def write_public_pem(path: Path, keypair: RSAKeyPair) -> Path:
    """Persist test SPKI public PEM into a temporary directory."""
    path.write_text(keypair.public_pem, encoding="utf-8")
    return path


def issue_test_jwt(
    keypair: RSAKeyPair,
    *,
    user_id: UUID | str = DEV_TEST_USER_ID,
    merchant_id: UUID | str | None = UUID("11111111-1111-4111-8111-111111111111"),
    role: str = "MERCHANT_ADMIN",
    permissions: list[str] | None = None,
    issuer: str = DEFAULT_ISSUER,
    audience: Any = None,
    iat: int | None = None,
    exp: int | None = None,
    nbf: int | None = None,
    algorithm: str = "RS256",
    extra_claims: dict[str, Any] | None = None,
    omit_claims: set[str] | None = None,
) -> str:
    """Issue a synthetic Module 1-compatible JWT signed with a test-only key."""
    now = int(time.time())
    payload: dict[str, Any] = {
        "userId": str(user_id) if isinstance(user_id, UUID) else user_id,
        "merchantId": str(merchant_id) if isinstance(merchant_id, UUID) else merchant_id,
        "role": role,
        "permissions": list(DEV_TEST_PERMISSIONS) if permissions is None else list(permissions),
        "iss": issuer,
        "aud": [DEFAULT_AUDIENCE] if audience is None else audience,
        "iat": now if iat is None else iat,
        "exp": (now + 300) if exp is None else exp,
    }
    if nbf is not None:
        payload["nbf"] = nbf
    if extra_claims:
        payload.update(extra_claims)
    if omit_claims:
        for key in omit_claims:
            payload.pop(key, None)

    return jwt.encode(payload, keypair.private_key, algorithm=algorithm)


def build_raw_jwt(
    header: dict[str, Any],
    payload_bytes: bytes,
    private_key: rsa.RSAPrivateKey | None = None,
) -> str:
    """Construct a raw compact JWS string for malformed/duplicate-key edge-case tests."""
    def _b64(data: bytes) -> str:
        return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")

    h_seg = _b64(json.dumps(header, separators=(",", ":")).encode("utf-8"))
    p_seg = _b64(payload_bytes)
    signing_input = f"{h_seg}.{p_seg}".encode("ascii")
    if private_key is None:
        return f"{h_seg}.{p_seg}."
    sig = private_key.sign(signing_input, padding.PKCS1v15(), hashes.SHA256())
    return f"{h_seg}.{p_seg}.{_b64(sig)}"

