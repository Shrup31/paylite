# PayLite Merchant Access

Merchant Access owns merchant registration and identity for PayLite. Registration creates a `PENDING` merchant and its first `MERCHANT_ADMIN` in one transaction, with a registration audit and a welcome email after commit. The module supports platform administrator provisioning, RS256 login and refresh sessions, and protected merchant lifecycle operations with audit, approval email and suspension revocation.

## Run locally

Use Java 21 and Maven from `merchant-access/`. The application uses Spring Boot 3.5.16, Spring Security 6.5.11, Hibernate, Liquibase and H2 in PostgreSQL compatibility mode. It listens on `127.0.0.1:8081`. The default H2 development database is `./data/merchant-access-local`. Liquibase applies the schema and Hibernate validates it.

### Configure RSA keys

Generate the pair once with OpenSSL in a private directory outside all Git checkouts. Restrict the private key to the account running the issuer. Reuse the same pair on restart.

```powershell
$keys = New-Item -ItemType Directory -Path (Join-Path $env:LOCALAPPDATA 'PayLite\merchant-access-keys')
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out (Join-Path $keys.FullName 'private.pem')
openssl pkey -in (Join-Path $keys.FullName 'private.pem') -pubout -out (Join-Path $keys.FullName 'public.pem')
$env:PAYLITE_JWT_PRIVATE_KEY_LOCATION = ([uri](Join-Path $keys.FullName 'private.pem')).AbsoluteUri
$env:PAYLITE_JWT_PUBLIC_KEY_LOCATION = ([uri](Join-Path $keys.FullName 'public.pem')).AbsoluteUri
```

The issuer needs a readable PKCS#8 private PEM (`BEGIN PRIVATE KEY`) and its matching SPKI public PEM (`BEGIN PUBLIC KEY`). The application fails startup if either key is missing, unreadable, invalid, undersized or mismatched. Configure only the matching SPKI public PEM in Modules 2–5. Coordinate public-key replacement with consumers, since validators using only the new key will reject tokens signed with the previous key. See the [draft JWT profile](JWT_CONTRACT_DRAFT.md).

| Property | Environment variable | Default |
| --- | --- | --- |
| `paylite.auth.jwt.private-key-location` | `PAYLITE_JWT_PRIVATE_KEY_LOCATION` | Required |
| `paylite.auth.jwt.public-key-location` | `PAYLITE_JWT_PUBLIC_KEY_LOCATION` | Required |
| `paylite.auth.jwt.issuer` | `PAYLITE_JWT_ISSUER` | `paylite-merchant-access` |
| `paylite.auth.jwt.audience` | `PAYLITE_JWT_AUDIENCE` | `paylite-api` |
| `paylite.auth.jwt.access-lifetime` | `PAYLITE_JWT_ACCESS_LIFETIME` | `5m` |
| `paylite.auth.jwt.refresh-lifetime` | `PAYLITE_JWT_REFRESH_LIFETIME` | `7d` |

Lifetimes are positive whole-second Spring Boot durations. After setting the key locations, run `mvn spring-boot:run`.

### Provision a platform administrator

Bootstrap is disabled by default and runs only on startup. In a protected local environment, set `PAYLITE_BOOTSTRAP_ENABLED=true` and provide `PAYLITE_BOOTSTRAP_EMAIL` and `PAYLITE_BOOTSTRAP_PASSWORD`. `PAYLITE_BOOTSTRAP_FULL_NAME` defaults to `Platform Administrator`. The corresponding settings are `paylite.auth.bootstrap.enabled`, `email`, `password` and `full-name` under the same prefix.

```powershell
$env:PAYLITE_BOOTSTRAP_ENABLED = 'true'
$env:PAYLITE_BOOTSTRAP_EMAIL = 'operator@example.test'
$env:PAYLITE_BOOTSTRAP_PASSWORD = [System.Net.NetworkCredential]::new(
    '', (Read-Host 'Bootstrap password' -AsSecureString)
).Password
try {
    mvn spring-boot:run
} finally {
    Remove-Item Env:PAYLITE_BOOTSTRAP_PASSWORD, Env:PAYLITE_BOOTSTRAP_EMAIL, Env:PAYLITE_BOOTSTRAP_ENABLED
}
```

Use an operator-chosen password of at least 15 Unicode code points and at most 72 UTF-8 bytes. The runner normalizes the email, hashes the password with BCrypt, and creates one enabled `PLATFORM_ADMIN` account for that identity with null merchant scope. Repeat provisioning for the same enabled platform identity preserves its password. A conflicting account fails startup. After verifying login, stop the instance, remove the bootstrap variables from its launch configuration, and restart. Restart against the same database to keep the account.

## HTTP API

| Method | Path | Request and success |
| --- | --- | --- |
| GET | `/api/health` | Returns the module name and `UP`. |
| POST | `/api/v1/merchants/register` | JSON `merchantName`, `merchantEmail`, `adminName`, `adminEmail`, `password`. Returns 201 with the merchant and admin IDs, merchant details, status and creation time. |
| POST | `/api/v1/auth/login` | JSON `email`, `password`. Returns 200 with a new token pair. |
| POST | `/api/v1/auth/refresh` | JSON `refreshToken`. Returns 200 with a rotated token pair. |
| POST | `/api/v1/auth/logout` | JSON `refreshToken`. Returns 204 with an empty body, including for repeated requests and unknown validly formed tokens. |
| POST | `/api/v1/platform/merchants/{merchantId}/approve` | Bodyless. Requires `PLATFORM_ADMIN` and `MERCHANT_APPROVE`. Moves `PENDING` to `ACTIVE`. |
| POST | `/api/v1/platform/merchants/{merchantId}/reject` | Bodyless. Requires `PLATFORM_ADMIN` and `MERCHANT_APPROVE`. Moves `PENDING` to `REJECTED`. |
| POST | `/api/v1/platform/merchants/{merchantId}/suspend` | Bodyless. Requires `PLATFORM_ADMIN` and `MERCHANT_SUSPEND`. Moves `ACTIVE` to `SUSPENDED`. |
| POST | `/api/v1/platform/merchants/{merchantId}/reactivate` | Bodyless. Requires `PLATFORM_ADMIN` and `MERCHANT_SUSPEND`. Moves `SUSPENDED` to `ACTIVE`. |

Login and refresh return `accessToken`, `refreshToken`, `tokenType` (`Bearer`) and `expiresIn` (JWT lifetime in seconds), with `Cache-Control: no-store`. The three auth routes use credentials in their JSON bodies. Send the access JWT in the `Authorization: Bearer <access-token>` header for protected operations. Refresh tokens are used only by Merchant Access.

RFC 7807 responses include stable codes and a correlation ID. Malformed requests return 400 `VALIDATION_ERROR`. Login denials return 401 `INVALID_CREDENTIALS`, refresh denials return 401 `INVALID_REFRESH_TOKEN`, and Bearer verification failures return 401 `INVALID_TOKEN`. Authenticated actors who lack a required authority receive 403 `ACCESS_DENIED`. Registration duplicates return 409 with `MERCHANT_EMAIL_EXISTS` or `USER_EMAIL_EXISTS`. Valid incoming `X-Correlation-Id` values are echoed and correlated with audit events. The application supplies an ID for absent or invalid values.

### Platform merchant lifecycle

The four actions take a UUID path parameter and accept an empty body and no query parameters. Each success returns 200 with `merchantId`, the resulting `status`, and `updatedAt` as a UTC ISO-8601 timestamp. The service rechecks the verified actor's current account, platform scope, role and grant before disclosing a missing merchant. `REJECTED` is terminal.

| HTTP | Problem code | When returned |
| --- | --- | --- |
| 400 | `VALIDATION_ERROR` | Invalid UUID, unexpected body or query parameters |
| 401 | `INVALID_TOKEN` | Missing, expired, invalid or tampered Bearer token |
| 403 | `ACCESS_DENIED` | Missing required authority or the current actor is ineligible |
| 404 | `MERCHANT_NOT_FOUND` | An authorized request targets an unknown merchant |
| 409 | `INVALID_MERCHANT_TRANSITION` | Illegal or repeated transition |
| 500 | `INTERNAL_SERVER_ERROR` | Unexpected persistence or mandatory audit failure |

Each successful transition commits with an audit containing the actor, merchant, previous and resulting status, UTC timestamp and correlation ID. Initial approval sends one best-effort confirmation to the registered merchant email after commit. Sender exceptions are logged with the correlation ID and the approval remains committed.

Suspension commits the status change, audit and merchant-wide refresh revocation together. Login and refresh fail for suspended merchants. Reactivation allows eligible users to sign in and start fresh sessions. Revoked refresh tokens stay revoked, and only initial approval triggers the confirmation. Previously issued access JWTs remain independently verifiable until their expiration.

### Login, refresh and logout behavior

Enabled, unlocked users of `ACTIVE` merchants and enabled, unlocked platform administrators can sign in and renew sessions. Five consecutive wrong passwords lock an eligible account for 15 minutes. Attempts during a lock do not extend it. The account unlocks at the deadline and a successful login resets the counter. Unknown, disabled and merchant-ineligible attempts do not accrue failures. Login preserves the password exactly as submitted.

Each login starts an independent refresh session. The issuer generates an opaque 32-byte random secret, returns its unpadded Base64URL representation, and stores a lowercase SHA-256 digest with the session metadata. Renewal checks current identity and grants, rotates the secret once, and retains the absolute expiry of the original session. Session issuance and expiry use whole-second UTC precision. A renewed access JWT is capped at that expiry. A replay of a revoked token receives 401 and leaves the current successor usable. Logout can use the current token or an identifiable predecessor to revoke that entire session. Previously issued access JWTs remain independently verifiable until they expire.

### JWT claims and authorities

The RS256 payload carries `userId`, `merchantId`, `role`, `permissions`, `iss`, `aud`, `iat` and `exp`. User IDs and merchant-scoped IDs are canonical UUID strings. The platform administrator's `merchantId` is explicit JSON null. `permissions` is a case-sensitive array of distinct persisted grants. Spring maps roles to `ROLE_<role>` and grants to `PERMISSION_<exact-permission>`. Verification checks issuer, audience and UTC NumericDate times with zero expiry skew. A token is expired at `exp`. [Draft JWT profile](JWT_CONTRACT_DRAFT.md)

### Swagger smoke test

For a disposable run in the shell where the key locations are configured, set the following before starting the app. Use a synthetic bootstrap identity for this run.

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:h2:mem:merchant_access_smoke;MODE=PostgreSQL;DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS'
$env:PAYLITE_EMAIL_LOG_DIRECTORY = Join-Path ([IO.Path]::GetTempPath()) ('paylite-smoke-' + [guid]::NewGuid())
```

1. Open Swagger UI and check that health returns 200. Register a synthetic merchant and check for 201, `PENDING` and a welcome email in the disposable email directory. Signing in as its first admin should return 401 until the merchant is active. [Swagger UI](http://127.0.0.1:8081/swagger-ui.html)
2. Sign in as the bootstrapped platform administrator. Check for HTTP 200, the token pair and `Cache-Control: no-store`. Inspect the Bearer scheme in the OpenAPI JSON. [OpenAPI JSON](http://127.0.0.1:8081/v3/api-docs)
3. Use **Authorize** with the platform access token. Execute `POST /api/v1/platform/merchants/{merchantId}/approve` for the ID from registration. Leave the request body empty and expect 200 with `ACTIVE` and a UTC `updatedAt`. Find one approval line addressed to the registered merchant contact in the disposable `emails.log`. Match its correlation ID with the response header.
4. Sign in as the first merchant admin and expect 200. Use that access token in **Authorize** for a platform action and expect 403. Restore the platform token and repeat approval to check for 409 and a single approval log entry.
5. Suspend the active merchant with the platform token. Verify that the merchant admin's login and refresh both return 401. Reactivate with the platform token and verify fresh merchant login succeeds and the old refresh token still returns 401. Register and reject a second pending merchant to check the terminal state.
6. With a fresh session, rotate the refresh token, then replay the predecessor and expect 401. Log out using the predecessor and confirm the successor now fails to refresh. Repeat logout and expect 204. Use the disposable platform account for a five-failure lockout check after completing the platform actions.

## Offline JWT fixtures

Use this command from the module with Java 21 and Maven. It runs a test-class entry point without Spring application startup or a database. [Spring Boot Maven Plugin documentation](https://docs.spring.io/spring-boot/3.5/maven-plugin/run.html)

```powershell
mvn spring-boot:test-run "-Dspring-boot.run.main-class=com.paylite.merchantaccess.support.OfflineTestTokens"
```

The helper prints the disposable output directory and saves `public.pem` plus `platform-admin.jwt`, `merchant-admin.jwt`, `merchant-staff.jwt`, `expired.jwt`, `wrong-key.jwt` and `insufficient-permissions.jwt`. Configure the exported public PEM in an isolated consumer test and read the JWT from file. Grants are synthetic subsets of the seed catalog. The positive tokens expire after five minutes. Keep the directory out of Git, API logs and reports. The signing keys exist only in memory.

## Logging and tests

Logback writes welcome and approval email to `logs/emails.log` by default. Choose the directory with `paylite.email.log-directory` or `PAYLITE_EMAIL_LOG_DIRECTORY`. Development file logging has no durable delivery or retry guarantee.

Run `mvn clean test` from the module. Spring integration tests use isolated in-memory H2 databases, ephemeral RSA keys, and normal Logback with a disposable email directory beneath `${java.io.tmpdir}/paylite-email-tests/`. The tests exercise lifecycle routes through the real Bearer chain and cover lockout, concurrent decisions and session operations, rollback, approval file output and credential redaction.

If Mockito self-attachment fails on Windows, run the suite with its cached startup agent.

```powershell
$agent = Join-Path $env:USERPROFILE '.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar'
mvn clean test "-DargLine=-javaagent:$agent"
```

## Design and remaining work

- **State.** Merchant transitions are enforced in the domain. Pending can be approved or rejected, active can be suspended, and suspended can be reactivated. Rejected is terminal.
- **Observer and Adapter.** Committed registration and approval events drive the welcome and approval notifications. `LogEmailSender` implements the `EmailSender` interface and writes a sanitized Logback entry.
- **Transactions and locking.** Login denials commit counter and audit changes before HTTP mapping. Rotation updates the predecessor and successor atomically. Lifecycle mutations and authentication lock the merchant first, then relevant users in stable ID order, then refresh tokens. Suspension captures its response before the bulk revocation flushes the status update and clears managed state. The audit still commits in the same transaction.

P3 implements secured merchant lifecycle operations, approval email, lifecycle audit and suspension revocation. P4 still covers merchant team management, tenant isolation, role-change and disable audits, and per-user session revocation. P5 covers shared contract publication, consumer acceptance, permission-catalog confirmation and cross-module verification.
