# PayLite Merchant Access

Merchant Access owns merchant registration, identity and team administration for PayLite. Registration creates a `PENDING` merchant and its first `MERCHANT_ADMIN` in one transaction, with a
registration audit and a welcome email after commit. The module supports platform administrator provisioning, RS256 login and refresh sessions, protected merchant lifecycle operations, and
merchant-scoped user management.

## Spec-first API

[Merchant Access v1](../api-spec/merchant-access-api-v1.yaml) is the approved OpenAPI 3.0.3 contract. Keep the repository layout intact. From `merchant-access/`, run the following to inspect generated
code or compile without running tests.

```powershell
mvn -B clean generate-sources
mvn -B compile
```

Run `mvn -B clean generate-sources` after changing the YAML, templates or generator options. BOAT 0.19.3's embedded goal skips existing output files even when the inputs change. A clean build also
clears obsolete generated types.

Maven runs `com.backbase.oss:boat-maven-plugin:0.19.3` once in `generate-sources` using `generate-spring-boot-embedded`. BOAT reads the sibling YAML, groups abstract Spring Boot 3 interfaces by tag
and registers `target/generated-sources/openapi/src/main/java` as a compile root. Under `com.paylite.merchantaccess.generated`, `api` contains interfaces and `dto` contains wire models. Reload Maven
in the IDE after generation. Never edit or commit these files. A clean build replaces them.

| Spring controller          | Generated interface     | Implemented operation IDs                                            |
|----------------------------|-------------------------|----------------------------------------------------------------------|
| HealthController           | HealthApi               | health                                                               |
| MerchantController         | MerchantRegistrationApi | registerMerchant                                                     |
| AuthController             | AuthenticationApi       | login, refreshTokens, logout                                         |
| PlatformMerchantController | PlatformMerchantApi     | approveMerchant, rejectMerchant, suspendMerchant, reactivateMerchant |
| UserManagementController   | MerchantUsersApi        | createUser, listUsers, updateUser, disableUser                       |

The interfaces own routing, binding and Jakarta `@Valid`. Controllers adapt generated inputs into existing service requests, then validate normalized names and emails. Credentials pass through
unchanged. `UserRoleInput` maps to a string so the service can check the actor and target before deciding whether assignment is forbidden or the role is unknown. The output enum allows only the two
merchant roles. PATCH rejects explicit nulls during binding and leaves omitted fields unchanged. `AuthenticatedRequest` obtains the verified JWT from Spring Security and checks original path and query
values before delegation. Response adapters convert instants to UTC offsets.

Two small BOAT templates in `src/main/boat/` cover v1's flat DTOs and JSON operations. The model template redacts all fields in `toString()`, respects write-only credentials and leaves password length
checks to the existing byte and code-point validators. The API template reuses BOAT parameter and return types and applies JSON negotiation only to successful representations. This keeps error media
types out of success mappings and allows 204 with a JSON Accept header.

Maven copies the approved YAML onto the classpath for local execution and packaging. SpringDoc loads that resource at startup and excludes inferred business
routes. [Swagger UI](http://127.0.0.1:8081/swagger-ui.html) uses [the published contract](http://127.0.0.1:8081/v3/api-docs). For API changes, agree and merge the YAML through the team's review
process first. Regenerate, review the signatures and templates, update adapters and test the HTTP behavior before submitting the implementation PR.

## Run locally

Use Java 21 and Maven from `merchant-access/`. The application uses Spring Boot 3.5.16, Spring Security 6.5.11, Hibernate, Liquibase and PostgreSQL. It listens on `127.0.0.1:8081`. The default
`postgres` profile connects to the `merchant_access` schema in `localhost:5432/paylite` as `paylite_merchant`. Set `PAYLITE_PG_PASSWORD` for this role. The optional `h2` profile uses
`./data/merchant-access-local`. Liquibase applies the schema and Hibernate validates it.

### Configure RSA keys

Generate the pair once with OpenSSL in a private directory outside all Git checkouts. Restrict the private key to the account running the issuer. Reuse the same pair on restart.

```powershell
$keys = New-Item -ItemType Directory -Path (Join-Path $env:LOCALAPPDATA 'PayLite\merchant-access-keys')
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out (Join-Path $keys.FullName 'private.pem')
openssl pkey -in (Join-Path $keys.FullName 'private.pem') -pubout -out (Join-Path $keys.FullName 'public.pem')
$env:PAYLITE_JWT_PRIVATE_KEY_LOCATION = ([uri](Join-Path $keys.FullName 'private.pem')).AbsoluteUri
$env:PAYLITE_JWT_PUBLIC_KEY_LOCATION = ([uri](Join-Path $keys.FullName 'public.pem')).AbsoluteUri
```

The issuer needs a readable PKCS#8 private PEM (`BEGIN PRIVATE KEY`) and its matching SPKI public PEM (`BEGIN PUBLIC KEY`). The application fails startup if either key is missing, unreadable, invalid,
undersized or mismatched. Configure only the matching SPKI public PEM in Modules 2–5. Coordinate public-key replacement with consumers, since validators using only the new key will reject tokens
signed with the previous key. See the [draft JWT profile](JWT_CONTRACT_DRAFT.md).

| Property                                | Environment variable               | Default                   |
|-----------------------------------------|------------------------------------|---------------------------|
| `paylite.auth.jwt.private-key-location` | `PAYLITE_JWT_PRIVATE_KEY_LOCATION` | Required                  |
| `paylite.auth.jwt.public-key-location`  | `PAYLITE_JWT_PUBLIC_KEY_LOCATION`  | Required                  |
| `paylite.auth.jwt.issuer`               | `PAYLITE_JWT_ISSUER`               | `paylite-merchant-access` |
| `paylite.auth.jwt.audience`             | `PAYLITE_JWT_AUDIENCE`             | `paylite-api`             |
| `paylite.auth.jwt.access-lifetime`      | `PAYLITE_JWT_ACCESS_LIFETIME`      | `5m`                      |
| `paylite.auth.jwt.refresh-lifetime`     | `PAYLITE_JWT_REFRESH_LIFETIME`     | `7d`                      |

Lifetimes are positive whole-second Spring Boot durations. After setting the key locations, run `mvn spring-boot:run`.

### Provision a platform administrator

Bootstrap is disabled by default and runs only on startup. In a protected local environment, set `PAYLITE_BOOTSTRAP_ENABLED=true` and provide `PAYLITE_BOOTSTRAP_EMAIL` and
`PAYLITE_BOOTSTRAP_PASSWORD`. `PAYLITE_BOOTSTRAP_FULL_NAME` defaults to `Platform Administrator`. The corresponding settings are `paylite.auth.bootstrap.enabled`, `email`, `password` and `full-name`
under the same prefix.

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

Use an operator-chosen password of at least 15 Unicode code points and at most 72 UTF-8 bytes. The runner normalizes the email, hashes the password with BCrypt, and creates one enabled
`PLATFORM_ADMIN` account for that identity with null merchant scope. Repeat provisioning for the same enabled platform identity preserves its password. A conflicting account fails startup. After
verifying login, stop the instance, remove the bootstrap variables from its launch configuration, and restart. Restart against the same database to keep the account.

## HTTP API

| Method | Path                                                 | Request and success                                                                                                                                                   |
|--------|------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| GET    | `/api/health`                                        | Returns the module name and `UP`.                                                                                                                                     |
| POST   | `/api/v1/merchants/register`                         | JSON `merchantName`, `merchantEmail`, `adminName`, `adminEmail`, `password`. Returns 201 with the merchant and admin IDs, merchant details, status and creation time. |
| POST   | `/api/v1/auth/login`                                 | JSON `email`, `password`. Returns 200 with a new token pair.                                                                                                          |
| POST   | `/api/v1/auth/refresh`                               | JSON `refreshToken`. Returns 200 with a rotated token pair.                                                                                                           |
| POST   | `/api/v1/auth/logout`                                | JSON `refreshToken`. Returns 204 with an empty body, including for repeated requests and unknown validly formed tokens.                                               |
| POST   | `/api/v1/platform/merchants/{merchantId}/approve`    | Bodyless. Requires `PLATFORM_ADMIN` and `MERCHANT_APPROVE`. Moves `PENDING` to `ACTIVE`.                                                                              |
| POST   | `/api/v1/platform/merchants/{merchantId}/reject`     | Bodyless. Requires `PLATFORM_ADMIN` and `MERCHANT_APPROVE`. Moves `PENDING` to `REJECTED`.                                                                            |
| POST   | `/api/v1/platform/merchants/{merchantId}/suspend`    | Bodyless. Requires `PLATFORM_ADMIN` and `MERCHANT_SUSPEND`. Moves `ACTIVE` to `SUSPENDED`.                                                                            |
| POST   | `/api/v1/platform/merchants/{merchantId}/reactivate` | Bodyless. Requires `PLATFORM_ADMIN` and `MERCHANT_SUSPEND`. Moves `SUSPENDED` to `ACTIVE`.                                                                            |
| POST   | `/api/v1/users`                                      | Creates an enabled merchant user and returns 201 with `UserView`.                                                                                                     |
| GET    | `/api/v1/users`                                      | Returns 200 with a tenant-scoped page of enabled and disabled users.                                                                                                  |
| PATCH  | `/api/v1/users/{userId}`                             | Updates one or more permitted fields and returns 200 with `UserView`.                                                                                                 |
| POST   | `/api/v1/users/{userId}/disable`                     | Bodyless. Disables the user and returns an empty 204, including repeat calls.                                                                                         |

Login and refresh return `accessToken`, `refreshToken`, `tokenType` (`Bearer`) and `expiresIn` (JWT lifetime in seconds), with `Cache-Control: no-store`. The three auth routes use credentials in their
JSON bodies. Send the access JWT in the `Authorization: Bearer <access-token>` header for protected operations. Refresh tokens are used only by Merchant Access.

RFC 7807 responses include stable codes and a correlation ID. Malformed requests return 400 `VALIDATION_ERROR`. Login denials return 401 `INVALID_CREDENTIALS`, refresh denials return 401
`INVALID_REFRESH_TOKEN`, and Bearer verification failures return 401 `INVALID_TOKEN`. Authenticated actors who lack a required authority receive 403 `ACCESS_DENIED`. Registration duplicates return 409
with `MERCHANT_EMAIL_EXISTS` or `USER_EMAIL_EXISTS`. Valid incoming `X-Correlation-Id` values are echoed and correlated with audit events. The application supplies an ID for absent or invalid values.

### Platform merchant lifecycle

The four actions take a UUID path parameter and accept an empty body and no query parameters. Each success returns 200 with `merchantId`, the resulting `status`, and `updatedAt` as a UTC ISO-8601
timestamp. The service rechecks the verified actor's current account, platform scope, role and grant before disclosing a missing merchant. `REJECTED` is terminal.

| HTTP | Problem code                  | When returned                                                 |
|------|-------------------------------|---------------------------------------------------------------|
| 400  | `VALIDATION_ERROR`            | Invalid UUID, unexpected body or query parameters             |
| 401  | `INVALID_TOKEN`               | Missing, expired, invalid or tampered Bearer token            |
| 403  | `ACCESS_DENIED`               | Missing required authority or the current actor is ineligible |
| 404  | `MERCHANT_NOT_FOUND`          | An authorized request targets an unknown merchant             |
| 409  | `INVALID_MERCHANT_TRANSITION` | Illegal or repeated transition                                |
| 500  | `INTERNAL_SERVER_ERROR`       | Unexpected persistence or mandatory audit failure             |

Each successful transition commits with an audit containing the actor, merchant, previous and resulting status, UTC timestamp and correlation ID. Initial approval sends one best-effort confirmation to
the registered merchant email after commit. Sender exceptions are logged with the correlation ID and the approval remains committed.

Suspension commits the status change, audit and merchant-wide refresh revocation together. Login and refresh fail for suspended merchants. Reactivation allows eligible users to sign in and start fresh
sessions. Revoked refresh tokens stay revoked, and only initial approval triggers the confirmation. Previously issued access JWTs remain independently verifiable until their expiration.

### Merchant team administration

All four routes require a Bearer token with `MERCHANT_ADMIN` and `USER_MANAGE`. The account must still belong to the signed merchant, be enabled and unlocked, and hold that role and grant in the
database. The merchant must be `ACTIVE`. Merchant staff and platform administrators receive 403. The service derives tenant scope from the verified token and applies it to target lookups, page items
and page totals. A foreign or unknown user ID returns 404 `USER_NOT_FOUND`.

- Create requires `fullName`, `email`, `password` and `role`. Assignable roles are `MERCHANT_ADMIN` and `MERCHANT_STAFF`. Team creation records a user audit. The new user signs in separately. Welcome
  email is sent on merchant registration.
- PATCH accepts any nonempty subset of `fullName`, `email` and `role`. Omitted fields retain their values. Explicit nulls, unknown fields and immutable fields receive 400. Disabled users can be edited
  and stay disabled.
- Name and email follow registration validation. Names are stripped and email is stripped and lowercased. A normalized login email is globally unique across merchants. New passwords must be nonblank,
  at least 15 Unicode code points and at most 72 UTF-8 bytes. BCrypt preserves meaningful whitespace.
- Use `page` (zero-based, default 0), `size` (1–100, default 20) and one `sort` pair such as `createdAt,asc` (the default). Sort fields are `id`, `fullName`, `email` and `createdAt`, with `asc` or
  `desc`. A separate ascending UUID tie-breaker stabilizes non-ID sorts. Out-of-range pages return an empty `content` array and scoped totals. PR #35 finalized the seven-field response.

```json
{
  "content": [
    {
      "userId": "1c880e3c-115f-41ff-9454-c95244de2496",
      "merchantId": "421fc704-3204-437a-8116-7eca9158fde0",
      "fullName": "Example Staff",
      "email": "staff@example.test",
      "role": "MERCHANT_STAFF",
      "enabled": true,
      "createdAt": "2026-12-14T05:30:00Z",
      "updatedAt": "2026-12-14T05:30:00Z"
    }
  ],
  "page": 1,
  "size": 1,
  "totalElements": 2,
  "totalPages": 2,
  "first": false,
  "last": true
}
```

All seven fields are required. `content` contains only the current merchant’s users, including disabled accounts. `page`, `size` and `totalPages` are int32. `totalElements` is int64. `first` is true
exactly on page zero. `last` is true when no subsequent page exists. Empty page zero has both flags true. Beyond the end, content is empty and scoped totals stay unchanged. A positive out-of-range
page has first false and last true. The server uses checked ceiling division. If the page count exceeds 2,147,483,647, the API returns the documented 500 `INTERNAL_SERVER_ERROR` without publishing a
truncated count.

Administrators can edit their own profile. Self-disable and self-demotion return 409 `SELF_ADMIN_CHANGE`. The merchant lock serializes team writes and protects the last enabled administrator. Removing
the last enabled administrator would return 409 `LAST_ADMIN_REQUIRED` if reached after the self-protection check.

Effective role changes and disablement commit the user update, target-only refresh revocation and success audit in one transaction. Audit details contain the previous and resulting role or enabled
state. Profile-only edits, unchanged roles and repeated disable calls leave sessions and mutation audit counts unchanged. Disabled users cannot log in or refresh. Eligible users can sign in after a
role change to obtain current permissions. Issued access JWTs remain verifiable by offline consumers until expiry. Merchant Access checks current account and grants on each team operation.

| HTTP | Problem codes                                                                                                |
|------|--------------------------------------------------------------------------------------------------------------|
| 400  | `VALIDATION_ERROR` for malformed input, unsupported fields or query parameters, or invalid IDs or pagination |
| 401  | `INVALID_TOKEN`                                                                                              |
| 403  | `ACCESS_DENIED`, `ROLE_ASSIGNMENT_FORBIDDEN` for attempted platform assignment                               |
| 404  | `USER_NOT_FOUND`                                                                                             |
| 409  | `USER_EMAIL_EXISTS`, `SELF_ADMIN_CHANGE`, `LAST_ADMIN_REQUIRED`                                              |
| 500  | `INTERNAL_SERVER_ERROR` for unexpected storage or mandatory audit failures                                   |

### Login, refresh and logout behavior

Enabled, unlocked users of `ACTIVE` merchants and enabled, unlocked platform administrators can sign in and renew sessions. Five consecutive wrong passwords lock an eligible account for 15 minutes.
Attempts during a lock do not extend it. The account unlocks at the deadline and a successful login resets the counter. Unknown, disabled and merchant-ineligible attempts do not accrue failures. Login
preserves the password exactly as submitted.

Each login starts an independent refresh session. The issuer generates an opaque 32-byte random secret, returns its unpadded Base64URL representation, and stores a lowercase SHA-256 digest with the
session metadata. Renewal checks current identity and grants, rotates the secret once, and retains the absolute expiry of the original session. Session issuance and expiry use whole-second UTC
precision. A renewed access JWT is capped at that expiry. A replay of a revoked token receives 401 and leaves the current successor usable. Logout can use the current token or an identifiable
predecessor to revoke that entire session. Previously issued access JWTs remain independently verifiable until they expire.

### JWT claims and authorities

The RS256 payload carries `userId`, `merchantId`, `role`, `permissions`, `iss`, `aud`, `iat` and `exp`. User IDs and merchant-scoped IDs are canonical UUID strings. The platform administrator's
`merchantId` is explicit JSON null. `permissions` is a case-sensitive array of distinct persisted grants. Spring maps roles to `ROLE_<role>` and grants to `PERMISSION_<exact-permission>`. Verification
checks issuer, audience and UTC NumericDate times with zero expiry skew. A token is expired at `exp`. [Draft JWT profile](JWT_CONTRACT_DRAFT.md)

### Swagger smoke test

For a disposable run in the shell where the key locations are configured, set the following before starting the app. Use a synthetic bootstrap identity for this run.

```powershell
$env:SPRING_PROFILES_ACTIVE = 'h2'
$env:SPRING_DATASOURCE_URL = 'jdbc:h2:mem:merchant_access_smoke;MODE=PostgreSQL;DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS'
$env:PAYLITE_EMAIL_LOG_DIRECTORY = Join-Path ([IO.Path]::GetTempPath()) ('paylite-smoke-' + [guid]::NewGuid())
```

1. Open Swagger UI and check that health returns 200. Register a synthetic merchant and check for 201, `PENDING` and a welcome email in the disposable email directory. Signing in as its first admin
   should return 401 until the merchant is active. [Swagger UI](http://127.0.0.1:8081/swagger-ui.html)
2. Sign in as the bootstrapped platform administrator. Check for HTTP 200, the token pair and `Cache-Control: no-store`. Inspect the Bearer scheme in the OpenAPI
   JSON. [OpenAPI JSON](http://127.0.0.1:8081/v3/api-docs)
3. Use **Authorize** with the platform access token. Execute `POST /api/v1/platform/merchants/{merchantId}/approve` for the ID from registration. Leave the request body empty and expect 200 with
   `ACTIVE` and a UTC `updatedAt`. Find one approval line addressed to the registered merchant contact in the disposable `emails.log`. Match its correlation ID with the response header.
4. Sign in as the first merchant admin and expect 200. Use that access token in **Authorize** for a platform action and expect 403. Restore the platform token and repeat approval to check for 409 and
   a single approval log entry.
5. Suspend the active merchant with the platform token. Verify that the merchant admin's login and refresh both return 401. Reactivate with the platform token and verify fresh merchant login succeeds
   and the old refresh token still returns 401. Register and reject a second pending merchant to check the terminal state.
6. With a fresh session, rotate the refresh token, then replay the predecessor and expect 401. Log out using the predecessor and confirm the successor now fails to refresh. Repeat logout and expect
    204. Use the disposable platform account for a five-failure lockout check after completing the platform actions.

#### Two-merchant team verification

1. Register two synthetic merchants, A and B, with distinct registration and login emails. Approve both through the platform routes. Sign in as each first administrator and keep their access tokens
   only in the disposable test session.
2. Authorize as A. Create a staff user and a second merchant administrator. List A with `size=1` and move to the next page. Check all seven fields, stable ordering and A's total. With three users,
   pages 0, 1 and 2 must return flag pairs (true, false), (false, false) and (false, true). Page 3 must be empty with the same totals. Authorize as B, create a staff user and copy its UUID.
3. Authorize as A again. Confirm B's row and count are absent from A's page. PATCH and disable B's staff UUID and an unused UUID. Compare the 404 codes and details. Send a user email already used by B
   and expect 409.
4. PATCH A's staff profile and promote the staff user. Verify an earlier refresh token for that user returns 401 and a fresh login supplies the admin role and grant. Disable the user with A's first
   administrator. Expect an empty 204 on both calls, a disabled row in A's list, and 401 on login and refresh as the disabled account.
5. Try self-disable and self-demotion as A's first administrator and expect 409. Repeat the four team actions as B's staff account and as the platform administrator and expect 403. Check that a
   request without Bearer credentials returns 401. Record status codes and correlation IDs only.

## Offline JWT fixtures

From `merchant-access/`, run the test helper with Maven and a JDK capable of compiling Java 21. It needs no running service or database.

```powershell
mvn spring-boot:test-run "-Dspring-boot.run.main-class=com.paylite.merchantaccess.support.OfflineTestTokens"
```

The helper prints a fresh directory under `${java.io.tmpdir}/paylite-offline-jwt-<random>/`. If your shell discards temporary files on exit, append
`"-Dspring-boot.run.jvmArguments=-Djava.io.tmpdir=target"` to the command. This puts the set under Git-ignored `merchant-access/target/` until the next Maven clean.

Each run creates new synthetic identities and RSA keys. Configure that directory's **`public.pem`** (SPKI, 2048-bit RSA) as the trusted key in an isolated consumer test. Read a JWT from the same
directory into the Bearer header without logging it. The private keys stay in memory. Never distribute one because it would let the holder sign arbitrary identities and grants. Keep fixtures out of
Git and logs.

| File                           | Expected use                                                                                                    |
|--------------------------------|-----------------------------------------------------------------------------------------------------------------|
| `platform-admin.jwt`           | Platform scope, explicit null `merchantId`, 7 grants. No payment grants.                                        |
| `merchant-admin.jwt`           | Merchant A administrator, 12 grants. Use for authorized operations on A.                                        |
| `merchant-staff.jwt`           | Merchant A staff, 7 grants. Can read payments. Must be denied refunds.                                          |
| `merchant-b-admin.jwt`         | Merchant B administrator, 12 grants. Must have no access to A's rows or totals.                                 |
| `expired.jwt`                  | Correct signature, expired staff token. Expect 401.                                                             |
| `wrong-key.jwt`                | Different signing key. Expect 401 with the exported PEM.                                                        |
| `insufficient-permissions.jwt` | A's administrator with an empty grant array. Expect 403 on actions requiring `USER_MANAGE` or `PAYMENT_CREATE`. |

1. Pin RS256 and verify the signature with the configured public key before trusting claims. Require `iss` equal to `paylite-merchant-access` and an `aud` string array containing `paylite-api`. The
   issuer emits `["paylite-api"]`.
2. Check integer UTC epoch seconds with zero skew, `iat <= now < exp`, and `nbf <= now` if present. Synchronize clocks. After five minutes, regenerate the whole set and reload the matching PEM. An
   expired positive token fails authentication before authorization can be tested. The deliberately expired fixture always fails.
3. Validate canonical lowercase UUIDs and the role-specific scope in the [draft JWT profile](JWT_CONTRACT_DRAFT.md). Require the allowed role and exact case-sensitive grant from the distinct
   `permissions` array. Scope data, counts and writes to the verified merchant and check resource ownership. A null platform scope grants no implicit tenant access. Use synthetic resources owned by
   the current run's merchants. The helper creates no database accounts.

### Module 2 payment grants

| Permission       | Roles in the current Liquibase seed |
|------------------|-------------------------------------|
| `PAYMENT_CREATE` | `MERCHANT_ADMIN`, `MERCHANT_STAFF`  |
| `PAYMENT_READ`   | `MERCHANT_ADMIN`, `MERCHANT_STAFF`  |
| `PAYMENT_CANCEL` | `MERCHANT_ADMIN`                    |
| `REFUND_CREATE`  | `MERCHANT_ADMIN`                    |

`PLATFORM_ADMIN` has no payment permissions. The fixture integration test compares all four positive tokens with the seeded roles. This mapping is compatible with Module 2's current requirements. The
shared profile remains a draft pending team approval, other owners' permission confirmations and actual consumer verification.

## Logging and tests

Logback writes welcome and approval email to `logs/emails.log` by default. Choose the directory with `paylite.email.log-directory` or `PAYLITE_EMAIL_LOG_DIRECTORY`. Development file logging has no
durable delivery or retry guarantee.

Run `mvn clean test` from the module. Spring integration tests use isolated in-memory H2 databases, ephemeral RSA keys, and normal Logback with a disposable email directory beneath
`${java.io.tmpdir}/paylite-email-tests/`. The tests exercise lifecycle and team routes through the real Bearer chain and cover lockout, tenant isolation, competing writes, session operations,
rollback, email file output and credential redaction.

If Mockito self-attachment fails on Windows, run the suite with its cached startup agent.

```powershell
$agent = Join-Path $env:USERPROFILE '.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar'
mvn -B clean test "-DargLine=-javaagent:$agent"
mvn -B package "-DargLine=-javaagent:$agent"
```

## Design and remaining work

- **State.** Merchant transitions are enforced in the domain. Pending can be approved or rejected, active can be suspended, and suspended can be reactivated. Rejected is terminal.
- **Observer and Adapter.** Committed registration and approval events drive the welcome and approval notifications. `LogEmailSender` implements the `EmailSender` interface and writes a sanitized
  Logback entry.
- **Transactions and locking.** Login denials commit counter and audit changes before HTTP mapping. Rotation updates the predecessor and successor atomically. Lifecycle mutations and authentication
  lock the merchant first, then relevant users in stable ID order, then refresh tokens. Suspension captures its response before the bulk revocation flushes the status update and clears managed state.
  The audit still commits in the same transaction.

| Original task                                      | Local status                                                                    |
|----------------------------------------------------|---------------------------------------------------------------------------------|
| 1. Registration with first administrator           | Implemented and covered by regression tests                                     |
| 2. Merchant lifecycle and platform approval        | Implemented and covered by State and API tests                                  |
| 3. Login, RS256 JWT, refresh and logout            | Implemented and covered by authentication and session tests                     |
| 4. Create, list, update and disable merchant users | Implemented and covered by tenant API tests                                     |
| 5. Roles, grants and permission checks             | Implemented and covered by platform and merchant-team authorization tests       |
| 6. Welcome and approval email via `EmailSender`    | Implemented and covered by disposable file checks                               |
| 7. Password policy, lockout and audit logging      | Implemented and covered by validation, authentication, audit and rollback tests |

The local contract tests compare handlers and Swagger documentation with the approved YAML and validate MockMvc responses against its schemas. Consumer verification and release acceptance remain open.
Only platform and merchant administrators receive `LEDGER_READ`. Confirm enforcement with Ledger before relying on staff denial. Module 1 issues user JWTs. The separate Invoices → Payments and
Payments → Ledger internal tokens are configured by those owners.
