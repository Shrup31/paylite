"""Automated tests for Module 1 RS256 JWT verification and FastAPI Bearer dependencies."""

import json
from pathlib import Path
import time
from uuid import UUID

from cryptography.hazmat.primitives import serialization
from fastapi import Depends, FastAPI
from fastapi.testclient import TestClient
import jwt
import pytest

from app.auth.dependencies import get_current_auth_context, get_current_user
from app.auth.jwt_handler import (
    JWTAuthenticationError,
    JWTConfigurationError,
    JWTVerifier,
    load_rsa_public_key,
    verify_access_token,
)
from app.auth.schemas import AuthenticatedUser
from app.config.settings import Settings
from tests.auth_helpers import (
    DEFAULT_AUDIENCE,
    DEFAULT_ISSUER,
    build_raw_jwt,
    generate_rsa_keypair,
    issue_test_jwt,
    write_public_pem,
)

USER_ID = UUID("1c880e3c-115f-41ff-9454-c95244de2496")
MERCHANT_ID = UUID("421fc704-3204-437a-8116-7eca9158fde0")


def test_valid_rs256_tokens_for_all_supported_roles() -> None:
    now = 1_800_000_000
    keypair = generate_rsa_keypair()
    verifier = JWTVerifier(public_key=keypair.public_key, clock=lambda: now)

    admin_token = issue_test_jwt(
        keypair,
        user_id=USER_ID,
        merchant_id=MERCHANT_ID,
        role="MERCHANT_ADMIN",
        permissions=["PAYMENT_READ", "LEDGER_READ", "REFUND_CREATE"],
        iat=now,
        exp=now + 300,
    )
    admin = verifier.verify_access_token(admin_token)
    assert admin.user_id == USER_ID
    assert admin.merchant_id == MERCHANT_ID
    assert admin.role == "MERCHANT_ADMIN"
    assert admin.permissions == ["PAYMENT_READ", "LEDGER_READ", "REFUND_CREATE"]

    staff_token = issue_test_jwt(
        keypair,
        user_id=USER_ID,
        merchant_id=MERCHANT_ID,
        role="MERCHANT_STAFF",
        permissions=["PAYMENT_READ", "ASSISTANT_USE"],
        iat=now,
        exp=now + 300,
    )
    staff = verifier.verify_access_token(staff_token)
    assert staff.role == "MERCHANT_STAFF"

    platform_token = issue_test_jwt(
        keypair,
        user_id=USER_ID,
        merchant_id=None,
        role="PLATFORM_ADMIN",
        permissions=[],
        iat=now,
        exp=now + 300,
    )
    platform = verifier.verify_access_token(platform_token)
    assert platform.role == "PLATFORM_ADMIN"
    assert platform.merchant_id is None
    assert platform.permissions == []


def test_jwt_verification_rejects_all_invalid_signatures_and_headers() -> None:
    now = 1_800_000_000
    keypair = generate_rsa_keypair()
    wrong_keypair = generate_rsa_keypair()
    verifier = JWTVerifier(public_key=keypair.public_key, clock=lambda: now)

    expired = issue_test_jwt(keypair, iat=now - 300, exp=now)
    with pytest.raises(JWTAuthenticationError):
        verifier.verify_access_token(expired)

    valid = issue_test_jwt(keypair, iat=now, exp=now + 300)
    h, p, s = valid.split(".")
    flipped_sig = ("A" if s[0] != "A" else "B") + s[1:]
    with pytest.raises(JWTAuthenticationError):
        verifier.verify_access_token(f"{h}.{p}.{flipped_sig}")

    wrong_key_tok = issue_test_jwt(wrong_keypair, iat=now, exp=now + 300)
    with pytest.raises(JWTAuthenticationError):
        verifier.verify_access_token(wrong_key_tok)

    hs256_tok = jwt.encode(
        {
            "userId": str(USER_ID),
            "merchantId": str(MERCHANT_ID),
            "role": "MERCHANT_ADMIN",
            "permissions": ["PAYMENT_READ"],
            "iss": DEFAULT_ISSUER,
            "aud": [DEFAULT_AUDIENCE],
            "iat": now,
            "exp": now + 300,
        },
        "symmetric-secret-that-is-32-bytes!",
        algorithm="HS256",
    )
    with pytest.raises(JWTAuthenticationError):
        verifier.verify_access_token(hs256_tok)

    none_tok = build_raw_jwt(
        {"alg": "none", "typ": "JWT"},
        json.dumps(
            {
                "userId": str(USER_ID),
                "merchantId": str(MERCHANT_ID),
                "role": "MERCHANT_ADMIN",
                "permissions": ["PAYMENT_READ"],
                "iss": DEFAULT_ISSUER,
                "aud": [DEFAULT_AUDIENCE],
                "iat": now,
                "exp": now + 300,
            }
        ).encode("utf-8"),
        None,
    )
    with pytest.raises(JWTAuthenticationError):
        verifier.verify_access_token(none_tok)


def test_jwt_verification_rejects_invalid_claims_and_identity() -> None:
    now = 1_800_000_000
    keypair = generate_rsa_keypair()
    verifier = JWTVerifier(public_key=keypair.public_key, clock=lambda: now)

    invalid_tokens = [
        issue_test_jwt(keypair, issuer="other-issuer", iat=now, exp=now + 300),
        issue_test_jwt(keypair, audience=["wrong-aud"], iat=now, exp=now + 300),
        issue_test_jwt(keypair, audience=DEFAULT_AUDIENCE, iat=now, exp=now + 300),
        issue_test_jwt(keypair, omit_claims={"userId"}, iat=now, exp=now + 300),
        issue_test_jwt(keypair, user_id="not-a-uuid", iat=now, exp=now + 300),
        issue_test_jwt(keypair, user_id=str(USER_ID).upper(), iat=now, exp=now + 300),
        issue_test_jwt(keypair, merchant_id=None, role="MERCHANT_ADMIN", iat=now, exp=now + 300),
        issue_test_jwt(keypair, role="MERCHANT_STAFF", omit_claims={"merchantId"}, iat=now, exp=now + 300),
        issue_test_jwt(keypair, role="PLATFORM_ADMIN", merchant_id=MERCHANT_ID, iat=now, exp=now + 300),
        issue_test_jwt(keypair, role="PLATFORM_ADMIN", omit_claims={"merchantId"}, iat=now, exp=now + 300),
        issue_test_jwt(keypair, role="SUPER_ADMIN", iat=now, exp=now + 300),
        issue_test_jwt(keypair, omit_claims={"permissions"}, iat=now, exp=now + 300),
        issue_test_jwt(keypair, extra_claims={"permissions": "PAYMENT_READ"}, iat=now, exp=now + 300),
        issue_test_jwt(keypair, permissions=[""], iat=now, exp=now + 300),
        issue_test_jwt(keypair, permissions=[" PAYMENT_READ"], iat=now, exp=now + 300),
        issue_test_jwt(keypair, permissions=["PAY\x01READ"], iat=now, exp=now + 300),
        issue_test_jwt(keypair, permissions=["P" * 51], iat=now, exp=now + 300),
        issue_test_jwt(keypair, permissions=["PAYMENT_READ", "PAYMENT_READ"], iat=now, exp=now + 300),
        issue_test_jwt(keypair, iat=now + 5, exp=now + 300),
        issue_test_jwt(keypair, iat=now, nbf=now + 5, exp=now + 300),
        build_raw_jwt(
            {"alg": "RS256", "typ": "JWT"},
            (
                f'{{"userId":"{USER_ID}","merchantId":"{MERCHANT_ID}","role":"MERCHANT_ADMIN",'
                f'"role":"MERCHANT_STAFF","permissions":["PAYMENT_READ"],"iss":"{DEFAULT_ISSUER}",'
                f'"aud":["{DEFAULT_AUDIENCE}"],"iat":{now},"exp":{now + 300}}}'
            ).encode("utf-8"),
            keypair.private_key,
        ),
    ]

    for bad_token in invalid_tokens:
        with pytest.raises(JWTAuthenticationError):
            verifier.verify_access_token(bad_token)


def test_load_rsa_public_key_rejects_missing_and_private_keys(tmp_path: Path) -> None:
    keypair = generate_rsa_keypair()
    with pytest.raises(JWTConfigurationError):
        load_rsa_public_key(tmp_path / "missing.pem")

    priv_pem_path = tmp_path / "private.pem"
    priv_pem_path.write_bytes(
        keypair.private_key.private_bytes(
            encoding=serialization.Encoding.PEM,
            format=serialization.PrivateFormat.PKCS8,
            encryption_algorithm=serialization.NoEncryption(),
        )
    )
    with pytest.raises(JWTConfigurationError):
        load_rsa_public_key(priv_pem_path)

    pub_pem_path = write_public_pem(tmp_path / "public.pem", keypair)
    settings = Settings(jwt_public_key_path=pub_pem_path)
    tok = issue_test_jwt(keypair, iat=int(time.time()), exp=int(time.time()) + 300)
    verified = verify_access_token(tok, settings=settings)
    assert verified.role == "MERCHANT_ADMIN"

    # Module 1 file:/// URI format works cleanly
    uri_settings = Settings(jwt_public_key_path=pub_pem_path.as_uri())
    assert verify_access_token(tok, settings=uri_settings).role == "MERCHANT_ADMIN"

    # Inline PEM string with escaped \n characters works cleanly
    escaped_pem = keypair.public_pem.replace("\n", "\\n")
    inline_settings = Settings(jwt_public_key=escaped_pem)
    assert verify_access_token(tok, settings=inline_settings).role == "MERCHANT_ADMIN"

    # Startup validation fails fast in production or when REQUIRE_JWT_ON_STARTUP=true
    from app.main import create_app
    from tests.mcp_helpers import StubQueryService

    with pytest.raises(JWTConfigurationError):
        create_app(
            settings=Settings(require_jwt_on_startup=True, jwt_public_key_path=None, jwt_public_key=None),
            warmup=False,
            query_service=StubQueryService(),
        )
    with pytest.raises(JWTConfigurationError):
        create_app(
            settings=Settings(app_env="production", jwt_public_key_path=None, jwt_public_key=None),
            warmup=False,
            query_service=StubQueryService(),
        )


def test_bearer_authentication_dependency_responses(tmp_path: Path) -> None:
    keypair = generate_rsa_keypair()
    pub_pem = write_public_pem(tmp_path / "public.pem", keypair)

    app = FastAPI()
    app.state.settings = Settings(jwt_public_key_path=pub_pem)

    @app.get("/protected")
    def protected(
        user: AuthenticatedUser = Depends(get_current_user),
        auth=Depends(get_current_auth_context),
    ):
        return {
            "user_id": str(user.user_id),
            "merchant_id": str(user.merchant_id),
            "has_token_in_scope": auth.access_token is not None,
        }

    client = TestClient(app)

    r_missing = client.get("/protected")
    assert r_missing.status_code == 401
    assert r_missing.headers.get("www-authenticate") == "Bearer"

    r_scheme = client.get("/protected", headers={"Authorization": "Basic dXNlcjpwYXNz"})
    assert r_scheme.status_code == 401

    assert client.get("/protected", headers={"Authorization": "Bearer   "}).status_code == 401

    now = int(time.time())
    expired = issue_test_jwt(keypair, iat=now - 300, exp=now - 5)
    assert client.get("/protected", headers={"Authorization": f"Bearer {expired}"}).status_code == 401
    assert client.get("/protected", headers={"Authorization": "Bearer not.a.jwt"}).status_code == 401

    valid = issue_test_jwt(
        keypair,
        user_id=USER_ID,
        merchant_id=MERCHANT_ID,
        iat=now - 5,
        exp=now + 300,
    )
    r_ok = client.get("/protected", headers={"Authorization": f"Bearer {valid}"})
    assert r_ok.status_code == 200
    assert r_ok.json()["has_token_in_scope"] is True

    unconfigured = FastAPI()
    unconfigured.state.settings = Settings(jwt_public_key_path=None)

    @unconfigured.get("/protected")
    def protected_unconf(user: AuthenticatedUser = Depends(get_current_user)):
        return {"ok": True}

    unconf_client = TestClient(unconfigured)
    assert unconf_client.get("/protected").status_code == 401
    assert (
        unconf_client.get("/protected", headers={"Authorization": f"Bearer {valid}"}).status_code
        == 503
    )


def test_invalid_pem_and_paylite_public_key_location_compatibility(tmp_path: Path) -> None:
    from cryptography.hazmat.primitives.asymmetric import ec

    from app.auth import (
        JWTAuthenticationError as ExportedJWTAuthError,
        JWTConfigurationError as ExportedJWTConfigError,
        JWTVerifier as ExportedJWTVerifier,
        load_rsa_public_key as exported_load_key,
        load_rsa_public_key_from_pem,
        verify_access_token as exported_verify,
    )

    assert ExportedJWTAuthError is JWTAuthenticationError
    assert ExportedJWTConfigError is JWTConfigurationError
    assert ExportedJWTVerifier is JWTVerifier
    assert exported_load_key is load_rsa_public_key
    assert exported_verify is verify_access_token

    # Invalid PEM format -> JWTConfigurationError
    with pytest.raises(JWTConfigurationError):
        load_rsa_public_key_from_pem("not-a-valid-pem")

    bad_pem_path = tmp_path / "bad.pem"
    bad_pem_path.write_text("-----BEGIN PUBLIC KEY-----\ninvalid\n-----END PUBLIC KEY-----", encoding="utf-8")
    with pytest.raises(JWTConfigurationError):
        load_rsa_public_key(bad_pem_path)

    # Non-RSA key (EC) -> JWTConfigurationError
    ec_priv = ec.generate_private_key(ec.SECP256R1())
    ec_pub_pem = ec_priv.public_key().public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    ).decode("utf-8")
    with pytest.raises(JWTConfigurationError):
        load_rsa_public_key_from_pem(ec_pub_pem)

    # Undersized RSA key (< 2048 bits) -> JWTConfigurationError
    small_rsa = generate_rsa_keypair(key_size=1024)
    with pytest.raises(JWTConfigurationError):
        load_rsa_public_key_from_pem(small_rsa.public_pem)

    # PAYLITE_JWT_PUBLIC_KEY_LOCATION file URI compatibility
    keypair = generate_rsa_keypair()
    pub_pem_path = write_public_pem(tmp_path / "module1-public.pem", keypair)
    tok = issue_test_jwt(keypair, iat=int(time.time()), exp=int(time.time()) + 300)
    from app.auth.auth_context import DEV_TEST_USER_ID

    compat_settings = Settings(paylite_jwt_public_key_location=pub_pem_path.as_uri())
    verified = verify_access_token(tok, settings=compat_settings)
    assert verified.user_id == DEV_TEST_USER_ID
    assert verified.role == "MERCHANT_ADMIN"

    bad_compat = Settings(paylite_jwt_public_key_location=(tmp_path / "does-not-exist.pem").as_uri())
    with pytest.raises(JWTConfigurationError):
        JWTVerifier.from_settings(bad_compat)
