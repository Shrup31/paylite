# PayLite Ledger — Module 3

## Overview

The Ledger module owns merchant payable accounts, append-only double-entry
journal postings, calculated balances, account statements, reversals, payout
postings and ledger reports. It stores no card data and does not read other
modules' database tables.

- Java 25, Spring Boot 3.5.9, Lombok 1.18.46, Maven Wrapper
- BOAT Maven Plugin 0.19.3 (contract-first API generation)
- Spring Security with internal token and RS256 JWT authentication
- H2 in PostgreSQL compatibility mode; Liquibase manages the ledger schema
- JUnit, Mockito, Surefire and Failsafe

## 1. Canonical OpenAPI contract

The single source of truth for the Ledger HTTP API is:

```text
paylite/api-spec/ledger-api-v1.yaml
```

Relative to the Ledger module: `../api-spec/ledger-api-v1.yaml`.

OpenAPI specification version: 3.0.3; API version: 1.0.0; base path:
`/api/v1/ledger`.

All changes to the HTTP contract must begin in this YAML and be reviewed by
Ledger and affected consumers (including Module 1 and Module 2). The YAML is
the canonical candidate until the team approves it; do not label a draft as
approved or merge breaking changes without consumer agreement.

The legacy file `ledger/api-spec/ledger-openapi.json` is obsolete as an
independent contract. Retire it after approval and consumer/reference checks.
If JSON is required, generate it directly from the canonical YAML, preferably
as an ignored build artifact. Do not manually maintain both formats.

## 2. Prerequisites and code generation

From the repository root:

```bash
cd ledger
java -version
./mvnw -version
./mvnw clean generate-sources
./mvnw compile
```

Use JDK 25 to match the current `pom.xml`. The included Maven Wrapper downloads
the configured Maven distribution when required.

BOAT is configured in `ledger/pom.xml`:

| Property      | Value                              |
|---------------|------------------------------------|
| Plugin        | com.backbase.oss:boat-maven-plugin |
| Version       | 0.19.3                             |
| Goal          | generate-spring-boot-embedded      |
| Phase         | generate-sources                   |
| Input         | ../api-spec/ledger-api-v1.yaml     |
| Output        | target/generated-sources/openapi   |
| API package   | com.paylite.ledger.generated.api   |
| Model package | com.paylite.ledger.generated.model |

The generated Java sources are under:

```text
ledger/target/generated-sources/openapi/src/main/java/com/paylite/ledger/generated/
├── api/
│   ├── AccountApi.java
│   ├── BalanceApi.java
│   ├── LedgerApi.java
│   ├── PayoutApi.java
│   ├── ReportApi.java
│   └── StatementApi.java
└── model/
    └── Generated request/response classes and enums
```

Never edit or commit generated files under `target/`. Regenerate them by
running Maven after changing the canonical contract.

## 3. Architecture

```text
Canonical OpenAPI YAML
        ↓
BOAT-generated API interfaces and models
        ↓
Spring REST controllers implementing the interfaces
        ↓
LedgerApiMapper (generated models ↔ internal DTOs)
        ↓
Existing services and posting strategies
        ↓
Repositories and Ledger database
```

The handwritten mapper is at
`src/main/java/com/paylite/ledger/mapper/LedgerApiMapper.java`. It converts
requests and responses, maps enums and UTC timestamps, preserves BigDecimal
precision, and validates internal request constraints.

Controllers implement generated interfaces instead of duplicating HTTP
mappings. The generated `AccountApi.callList()` method implements the account
listing operation. Existing domain DTOs (`Requests` and `Responses`), services,
repositories, entities and posting strategies remain independent of BOAT.

The current-user provider obtains the JWT-backed user from Spring Security.
The pagination adapter bridges generated query parameters to Spring Data
Pageable. The global exception handler preserves business error codes and
handles request validation in ProblemDetail responses.

## 4. Run the service and view Swagger

Supply `PAYLITE_LEDGER_INTERNAL_TOKEN` through protected environment configuration before starting from `ledger/`.

```bash
./mvnw spring-boot:run
```

- Service: http://localhost:8083
- Swagger UI: http://localhost:8083/swagger-ui/index.html
- Swagger redirect: http://localhost:8083/swagger-ui.html
- Runtime OpenAPI JSON: http://localhost:8083/v3/api-docs

Runtime documentation is useful for inspection; the repository YAML is the
source contract. A runtime-generated specification is not a second editable
source of truth.

Local database: `../data/ledgerdb-v2`. Liquibase manages the `ledger` schema
and its accounts, journal_transactions, journal_entries and posting_references
tables. Tests use an in-memory H2 database.

## 5. Authentication

For integrated testing, obtain an authorized Module 1 RS256 JWT. The Ledger
service validates it using the configured Module 1 public key. Required
claims: userId, merchantId, role, permissions, iss, aud, iat, exp (optional nbf).
Ledger validates the signature, canonical UUIDs, role/scope, exact grants,
issuer, audience and timestamps. Configuration:

- PAYLITE_JWT_PUBLIC_KEY_LOCATION=file:/absolute/path/to/module1-public.pem
- PAYLITE_JWT_ISSUER=paylite-merchant-access
- PAYLITE_JWT_AUDIENCE=paylite-api

Platform administrators must have an explicit null merchantId. Merchant roles
need a merchant UUID and LEDGER_READ for Ledger reads. The current Module 1
staff seed lacks LEDGER_READ. Staff reads require Module 1 to grant it.
Account creation requires PLATFORM_ADMIN. See the table below for other grants.

Only capture and refund accept the Payments internal token. Set
`PAYLITE_LEDGER_INTERNAL_TOKEN` to a nonblank shared secret, distinct from the
Invoice integration secret. Missing or blank configuration prevents startup.
Module 2 must send that exact value once in `X-Internal-Token` to the Ledger base
URL (locally `http://localhost:8083`). A bearer JWT alone returns 401 on these
routes. The current Payments bearer adapter and shared integration notes need
updating before live use. Keep the token out of clients, logs and source control.

For standalone development only, the test-scope DevTokenPrinter helper can
issue locally signed tokens. Never commit private keys or tokens. If a new
local key pair is needed, generate it separately from the shared Module 1 key:

```bash
mkdir -p dev-keys
umask 077
test -f dev-keys/private.pem || openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out dev-keys/private.pem
openssl pkey -pubout -in dev-keys/private.pem -out dev-keys/public.pem
./mvnw test-compile dependency:build-classpath -DincludeScope=test -Dmdep.outputFile=target/dev-classpath.txt
java -cp "target/test-classes:target/classes:$(cat target/dev-classpath.txt)" com.paylite.ledger.DevTokenPrinter PLATFORM_ADMIN null LEDGER_READ,PAYOUT_CREATE,TRIAL_BALANCE_READ,LEDGER_REVERSE
```

Start a development-only instance with the matching local public key:

```bash
./mvnw spring-boot:run -Dspring-boot.run.arguments="--spring.security.oauth2.resourceserver.jwt.public-key-location=file:./dev-keys/public.pem"
```

Use development JWTs only for the JWT routes. Never use development keys for
integration with real Module 1 or production.

### Optional compatibility with the existing Payments client (local integration)

Default posting authentication stays X-Internal-Token. If Module 2 cannot change
its current Bearer header, set PAYLITE_LEDGER_LEGACY_BEARER_ENABLED=true in Ledger
and PAYLITE_LEDGER_SERVICE_TOKEN to the **same dedicated opaque random secret**
that Ledger receives in PAYLITE_LEDGER_INTERNAL_TOKEN. Generate a secret with
openssl rand -hex 32; never use a merchant/admin JWT. Payments source is unchanged.

In this opt-in mode, capture/refund accept exactly one of X-Internal-Token or
Authorization: Bearer <dedicated secret>, never both; other routes still use
RS256 user JWTs. Wrong tokens, duplicate headers, and signed user JWTs cannot post.
This is a backwards-compatible local transport adapter, not a new posting role.
The canonical OpenAPI contract still advertises X-Internal-Token; team approval
is required before making the alias part of the permanent cross-module contract.
The refund contract and persisted 422 rejection are unchanged: Payments must
separately handle terminal rejection correctly. Never return false success.

## 6. API endpoints and security

| Method | Path                                     | Required authority                                 |
|--------|------------------------------------------|----------------------------------------------------|
| POST   | /api/v1/ledger/capture                   | X-Internal-Token                                   |
| POST   | /api/v1/ledger/refund                    | X-Internal-Token                                   |
| POST   | /api/v1/ledger/transactions/{id}/reverse | PLATFORM_ADMIN + LEDGER_REVERSE                    |
| POST   | /api/v1/ledger/payouts                   | PLATFORM_ADMIN + PAYOUT_CREATE                     |
| POST   | /api/v1/ledger/accounts                  | PLATFORM_ADMIN                                     |
| GET    | /api/v1/ledger/accounts                  | LEDGER_READ; merchant-scoped unless platform admin |
| GET    | /api/v1/ledger/accounts/{id}             | LEDGER_READ; account owner or platform admin       |
| GET    | /api/v1/ledger/accounts/{id}/balance     | LEDGER_READ; account owner or platform admin       |
| GET    | /api/v1/ledger/accounts/{id}/statement   | LEDGER_READ; account owner or platform admin       |
| GET    | /api/v1/ledger/reports/daily-summary     | LEDGER_READ; merchant owner or platform admin      |
| GET    | /api/v1/ledger/reports/trial-balance     | PLATFORM_ADMIN + TRIAL_BALANCE_READ                |

Money-moving POSTs require a nonblank Idempotency-Key of at most 100
characters. A new posting returns 201; an exact replay returns 200;
conflicting reuse returns 409. Module 2 uses capture:<paymentId> or
refund:<refundId> (canonical UUID). An atomic SHA-256 request fingerprint
includes operation, merchant, currency, amount, fee, net, bank, description,
and (for reversals) original transaction ID and reason. Monetary trailing zeros
are equivalent; changed defined fields are not.

Liquibase change 005 adds request_fingerprint without modifying old changesets.
Existing rows are left intact with a null fingerprint. Historical refund gross
and fee cannot be recovered reliably from net entries. A retry of an
unverifiable legacy reference deliberately returns 409 IDEMPOTENCY_KEY_REUSED;
reconcile with the original Payments record and do not retry using a new key.
Back up existing data before migration and test on a separate copy. Do not
roll back/drop the fingerprint column after new postings.

Refunds debit the merchant payable and credit customer clearing for the full
positive amount. Payments owns eligibility, currency and cumulative refund caps.
Send fee=0 and net=amount. A 1000 capture with a 20 fee followed by a 400 refund
leaves 580 payable and 20 fee income. Refunding all 1000 requires another 20
in merchant funds. Ledger never rounds excess fractional input.

Migration 004 adds failure_code to posting_references. Under account locks,
a definitive insufficient refund stores its fingerprint and INSUFFICIENT_BALANCE
with no transaction ID or journal change. The same key and payload replay 422
even after funding. Changed valid content returns 409 IDEMPOTENCY_KEY_REUSED.
After funding, Payments must issue a new refundId and key for a new attempt.
For timeouts or unknown outcomes, reconcile or retry the original key and payload.

X-Correlation-Id accepts 1–64 ASCII letters, digits, dots, underscores or hyphens.
Missing, empty or invalid input gets a UUID. The resolved value appears in MDC,
response headers and problem bodies and is excluded from the fingerprint.

Account and statement pages contain content, page, size, totalElements (int64),
totalPages (int32), first and last. Defaults are page 0 and size 20. Negative pages,
sizes outside 1–100 and malformed parameters return 400. Beyond the last page,
content is empty and totals are preserved. Sorting defaults to createdAt,desc.
Repeat parameters for tie breaking, e.g. `sort=createdAt,desc&sort=id,asc`.

## 7. Automated testing

From `ledger/`:

```bash
./mvnw clean generate-sources
./mvnw compile
./mvnw -Dtest=LedgerApiMapperTest test
./mvnw test
./mvnw clean verify
```

Surefire runs unit tests (*Test, *Tests), while Failsafe runs integration
tests (*IT) during verify. The existing suite includes:

- LedgerApiMapperTest — request/response conversion and validation
- LedgerPostingExecutorTest, BalanceServiceTest, CaptureStrategyTest
- LedgerApplicationTests — application context
- LedgerApiIT — HTTP endpoints, authorization, idempotency and validation
- LedgerAcceptanceIT — transaction/reversal and reporting workflows
- LedgerCrossModuleIT — service key format, strict grants, full/partial refund,
  fractional trailing zeros, request conflict and balance
- LedgerJwtClaimsValidatorTest — JWT claim validation
- RequestFingerprintTest — deterministic complete-request hashing
- ConcurrentPostingIT — concurrent posting and account creation

Run the pagination tests separately with

```bash
./mvnw -Dtest=PaginationAdapterTest test
```

Reports are in `target/surefire-reports/` and `target/failsafe-reports/`.
Do not approve the migration until the full clean verify build succeeds.

## 8. Manual testing

Use Swagger UI with the canonical YAML. Older samples may show obsolete authentication or refund fields.

1. Authorize with a valid token.
2. Create a merchant account or make an authorized capture.
3. Submit a new capture and confirm 201 with balanced journal totals.
4. Replay exactly the same capture and key; confirm 200 and idempotentReplay.
5. Reuse that key with a different valid payload; confirm 409.
6. List accounts, get the merchant account ID, check balance and statement.
7. Test refund, payout, reversal, daily summary and trial balance with suitable
   account balances and required roles.
8. Test missing headers, malformed input, invalid amounts, date ranges,
   sorting and unauthorized merchant access.
9. Test both a single sort expression and repeated sort query parameters.
10. Confirm the runtime request/response shapes and status codes match the
    canonical contract, and verify live Module 1/Module 2 calls separately.

Use only local/test transactions, not real customer payments.

## 9. Design decisions

- Strategy and factory patterns choose the posting rules by transaction type.
- Account creation uses striped synchronization and a separate transaction.
- Posting locks affected rows in deterministic UUID order, then persists the
  transaction, entries and unique posting reference atomically.
- Journal entries are immutable. Reversals append opposite entries.
- BigDecimal represents money; DB amounts use DECIMAL(19,4) and the API uses
  two-decimal amounts. Internal validation retains monetary constraints.
- Daily reports use UTC and report merchant payable movement as net.
- Correlation logs omit authorization headers and secrets.

## 10. Integration and release checklist

- Confirm Module 1 public key, issuer, audience and access JWT claims.
- Confirm Module 1 grants LEDGER_READ to authorized users, with corresponding
  AI adapter permission mapping. Merchant staff lacking LEDGER_READ are denied.
- Confirm Module 2 calls Ledger using matching request/response contracts,
  stable reference keys, and the retained-fee refund policy.
- Confirm Module 4 sends required invoiceNumber and X-Internal-Token to Payments;
  confirm Module 5 uses a real merchant-scoped Ledger read adapter.
- Reconcile legacy references before migration if unresolved postings exist.
- Confirm the canonical YAML is approved and old JSON consumers are migrated.
- Run the full Maven build and manual contract tests.
- Review changes to other modules separately; do not commit unrelated files,
  target directories, logs, data files, private keys or tokens.
- Submit a pull request to the team's agreed target branch and wait for
  required CI and team approval before merging.

H2 is for local development. Multi-instance production deployment requires a
shared database such as PostgreSQL and deployment validation.
