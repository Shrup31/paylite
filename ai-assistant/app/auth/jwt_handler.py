"""RS256 JWT verification matching Module 1 (Merchant Access) token contract."""

import base64
from collections.abc import Callable
import json
from pathlib import Path
import time
from typing import Any
from urllib.parse import urlparse
from urllib.request import url2pathname
from uuid import UUID

from cryptography.hazmat.primitives.asymmetric.rsa import RSAPublicKey
from cryptography.hazmat.primitives.serialization import load_pem_public_key
import jwt
from jwt import PyJWTError

from app.auth.schemas import SUPPORTED_ROLES, AuthenticatedUser
from app.config.settings import Settings, get_settings

_MIN_RSA_KEY_BITS = 2048
_MAX_PERMISSION_LENGTH = 50


class JWTAuthenticationError(Exception):
    """Raised when an access token fails signature, structure, timing, or claim validation."""

    def __init__(self, detail: str = "Invalid or expired authentication token.") -> None:
        super().__init__(detail)
        self.detail = detail


class JWTConfigurationError(Exception):
    """Raised when JWT public key or verifier configuration is missing or invalid."""


def _reject_duplicate_keys(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    obj: dict[str, Any] = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError(f"Duplicate JSON claim key detected: {key}")
        obj[key] = value
    return obj


def _decode_json_segment_strict(segment: str) -> dict[str, Any]:
    if not segment:
        raise ValueError("Empty JWT segment.")
    padded = segment + "=" * (-len(segment) % 4)
    try:
        raw_bytes = base64.urlsafe_b64decode(padded.encode("ascii"))
        parsed = json.loads(
            raw_bytes.decode("utf-8"),
            object_pairs_hook=_reject_duplicate_keys,
        )
    except Exception as exc:
        raise ValueError("Malformed JWT JSON segment.") from exc
    if not isinstance(parsed, dict):
        raise ValueError("JWT segment must be a JSON object.")
    return parsed


def _is_canonical_lowercase_uuid(value: Any) -> bool:
    if not isinstance(value, str) or len(value) != 36:
        return False
    try:
        return str(UUID(value)) == value
    except ValueError:
        return False


def _is_int_epoch(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool) and value >= 0


def _contains_iso_control(text: str) -> bool:
    for ch in text:
        code = ord(ch)
        if code < 0x20 or code == 0x7F or (0x80 <= code <= 0x9F):
            return True
    return False


def _coerce_key_path(public_key_path: Path | str) -> Path:
    if isinstance(public_key_path, Path):
        return public_key_path
    if not isinstance(public_key_path, str) or not public_key_path.strip():
        raise JWTConfigurationError("Configured JWT public key path is empty.")
    raw = public_key_path.strip().strip("\"'")
    if raw.lower().startswith("file:"):
        parsed = urlparse(raw)
        uri_path = url2pathname(parsed.path or raw[5:])
        return Path(uri_path)
    return Path(raw)


def load_rsa_public_key_from_pem(pem_text: str) -> RSAPublicKey:
    """Parse and validate an SPKI RSA public PEM string (>= 2048 bits). Never loads private keys."""
    if not isinstance(pem_text, str) or not pem_text.strip():
        raise JWTConfigurationError("Configured JWT public key PEM is empty.")

    normalized = pem_text.strip()
    if "\\n" in normalized:
        normalized = normalized.replace("\\r\\n", "\n").replace("\\n", "\n")

    if "PRIVATE KEY" in normalized:
        raise JWTConfigurationError(
            "JWT public key configuration must reference an SPKI public key, not a private key."
        )

    try:
        key = load_pem_public_key(normalized.encode("utf-8"))
    except Exception as exc:
        raise JWTConfigurationError(
            "Configured JWT public key is not a valid PEM public key."
        ) from exc

    if not isinstance(key, RSAPublicKey):
        raise JWTConfigurationError("Configured JWT public key must be an RSA key.")
    if key.key_size < _MIN_RSA_KEY_BITS:
        raise JWTConfigurationError(
            f"Configured RSA public key size ({key.key_size} bits) is below {_MIN_RSA_KEY_BITS} bits."
        )
    return key


def load_rsa_public_key(public_key_path: Path | str) -> RSAPublicKey:
    """Load and validate an SPKI RSA public PEM key (>= 2048 bits). Never loads private keys."""
    path = _coerce_key_path(public_key_path)
    if not path.exists() or not path.is_file():
        raise JWTConfigurationError(
            "Configured JWT public key file does not exist or is not a file."
        )

    try:
        pem_text = path.read_text(encoding="utf-8")
    except OSError as exc:
        raise JWTConfigurationError("Unable to read configured JWT public key file.") from exc

    return load_rsa_public_key_from_pem(pem_text)


class JWTVerifier:
    """Verifies Module 1 RS256 access JWTs against the configured SPKI RSA public key."""

    def __init__(
        self,
        *,
        public_key: RSAPublicKey,
        algorithm: str = "RS256",
        issuer: str = "paylite-merchant-access",
        audience: str = "paylite-api",
        clock: Callable[[], int] | None = None,
    ) -> None:
        if algorithm != "RS256":
            raise JWTConfigurationError(
                f"Unsupported JWT algorithm '{algorithm}'. Only RS256 is permitted."
            )
        if not isinstance(issuer, str) or not issuer.strip():
            raise JWTConfigurationError("JWT issuer must not be empty.")
        if not isinstance(audience, str) or not audience.strip():
            raise JWTConfigurationError("JWT audience must not be empty.")
        if not isinstance(public_key, RSAPublicKey):
            raise JWTConfigurationError("Configured JWT public key must be an RSA key.")
        if public_key.key_size < _MIN_RSA_KEY_BITS:
            raise JWTConfigurationError(
                f"Configured RSA public key size ({public_key.key_size} bits) is below {_MIN_RSA_KEY_BITS} bits."
            )

        self.public_key = public_key
        self.algorithm = algorithm
        self.issuer = issuer.strip()
        self.audience = audience.strip()
        self._clock = clock or (lambda: int(time.time()))

    @classmethod
    def from_settings(
        cls,
        settings: Settings | None = None,
        *,
        clock: Callable[[], int] | None = None,
    ) -> "JWTVerifier":
        """Build a `JWTVerifier` from application settings (`JWT_PUBLIC_KEY_PATH`, `JWT_PUBLIC_KEY`, or `PAYLITE_JWT_PUBLIC_KEY_LOCATION`)."""
        cfg = settings or get_settings()
        key_path = cfg.resolved_jwt_public_key_path
        inline_pem = cfg.normalized_jwt_public_key_pem
        explicit = getattr(cfg, "_explicit_init_fields", frozenset())
        inline_explicit = (
            "jwt_public_key" in explicit
            and "jwt_public_key_path" not in explicit
            and "paylite_jwt_public_key_location" not in explicit
        )
        if inline_explicit and inline_pem is not None:
            public_key = load_rsa_public_key_from_pem(inline_pem)
        elif key_path is not None:
            public_key = load_rsa_public_key(key_path)
        elif inline_pem is not None:
            public_key = load_rsa_public_key_from_pem(inline_pem)
        else:
            raise JWTConfigurationError(
                "JWT public key is not configured. Set JWT_PUBLIC_KEY_PATH, JWT_PUBLIC_KEY, "
                "or PAYLITE_JWT_PUBLIC_KEY_LOCATION to Module 1's SPKI RSA public PEM."
            )
        return cls(
            public_key=public_key,
            algorithm=cfg.jwt_algorithm,
            issuer=cfg.resolved_jwt_issuer,
            audience=cfg.resolved_jwt_audience,
            clock=clock,
        )

    def verify_access_token(self, token: str) -> AuthenticatedUser:
        """Verify RS256 signature, issuer, audience, timestamps, and Module 1 identity claims."""
        if not isinstance(token, str) or not token.strip():
            raise JWTAuthenticationError()
        raw_token = token.strip()
        parts = raw_token.split(".")
        if len(parts) != 3 or any(not p for p in parts):
            raise JWTAuthenticationError()

        try:
            header = _decode_json_segment_strict(parts[0])
            raw_claims = _decode_json_segment_strict(parts[1])
        except ValueError as exc:
            raise JWTAuthenticationError() from exc

        if header.get("alg") != "RS256" or "crit" in header:
            raise JWTAuthenticationError()

        try:
            jwt.decode(
                raw_token,
                key=self.public_key,
                algorithms=["RS256"],
                options={
                    "verify_signature": True,
                    "verify_exp": False,
                    "verify_nbf": False,
                    "verify_iat": False,
                    "verify_aud": False,
                    "verify_iss": False,
                },
            )
        except PyJWTError as exc:
            raise JWTAuthenticationError() from exc

        self._validate_claims(raw_claims)
        return AuthenticatedUser(
            userId=UUID(raw_claims["userId"]),
            merchantId=(
                None
                if raw_claims["merchantId"] is None
                else UUID(raw_claims["merchantId"])
            ),
            role=raw_claims["role"],
            permissions=list(raw_claims["permissions"]),
        )

    def _validate_claims(self, claims: dict[str, Any]) -> None:
        if claims.get("iss") != self.issuer or not isinstance(claims.get("iss"), str):
            raise JWTAuthenticationError()

        aud = claims.get("aud")
        if not isinstance(aud, list) or not aud:
            raise JWTAuthenticationError()
        if any(not isinstance(item, str) or not item.strip() for item in aud):
            raise JWTAuthenticationError()
        if self.audience not in aud:
            raise JWTAuthenticationError()

        iat = claims.get("iat")
        exp = claims.get("exp")
        if not _is_int_epoch(iat) or not _is_int_epoch(exp):
            raise JWTAuthenticationError()

        now = int(self._clock())
        if iat > now or exp <= now or exp <= iat:
            raise JWTAuthenticationError()

        if "nbf" in claims:
            nbf = claims["nbf"]
            if not _is_int_epoch(nbf) or nbf > now:
                raise JWTAuthenticationError()

        user_id = claims.get("userId")
        if not _is_canonical_lowercase_uuid(user_id):
            raise JWTAuthenticationError()

        role = claims.get("role")
        if not isinstance(role, str) or role not in SUPPORTED_ROLES:
            raise JWTAuthenticationError()

        if "merchantId" not in claims:
            raise JWTAuthenticationError()
        merchant_id = claims["merchantId"]
        if role == "PLATFORM_ADMIN":
            if merchant_id is not None:
                raise JWTAuthenticationError()
        else:
            if not _is_canonical_lowercase_uuid(merchant_id):
                raise JWTAuthenticationError()

        permissions = claims.get("permissions")
        if not isinstance(permissions, list):
            raise JWTAuthenticationError()
        seen: set[str] = set()
        for perm in permissions:
            if not isinstance(perm, str):
                raise JWTAuthenticationError()
            if (
                not perm.strip()
                or len(perm) > _MAX_PERMISSION_LENGTH
                or perm != perm.strip()
                or _contains_iso_control(perm)
                or perm in seen
            ):
                raise JWTAuthenticationError()
            seen.add(perm)


def verify_access_token(
    token: str,
    *,
    settings: Settings | None = None,
    public_key: RSAPublicKey | None = None,
    clock: Callable[[], int] | None = None,
) -> AuthenticatedUser:
    """Verify a Module 1 RS256 access JWT and return an `AuthenticatedUser`."""
    cfg = settings or get_settings()
    if public_key is not None:
        verifier = JWTVerifier(
            public_key=public_key,
            algorithm=cfg.jwt_algorithm,
            issuer=cfg.resolved_jwt_issuer,
            audience=cfg.resolved_jwt_audience,
            clock=clock,
        )
    else:
        verifier = JWTVerifier.from_settings(cfg, clock=clock)
    return verifier.verify_access_token(token)
