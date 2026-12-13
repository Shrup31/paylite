# PayLite Ledger (Module 3)

## What it does

Owns merchant payable accounts, append-only double-entry journal postings, calculated balances, account statements,
reversals, and ledger reports. It stores no card data and reads no other module's tables. H2 runs in PostgreSQL
compatibility mode; Liquibase owns the `ledger` schema (`accounts`, `journal_transactions`, `journal_entries`, and
`posting_references`).

## How to run and verify

Requires JDK 21+ and Maven (or the included Maven Wrapper `./mvnw`).

- **Build and run all unit and integration tests:**
  ```bash
  ./mvnw clean verify
  ```
  Maven Surefire executes unit tests (`*Test`, `*Tests`) and Maven Failsafe executes integration and concurrency tests
  (`*IT`). `maven-dependency-plugin` resolves `byte-buddy-agent` as a `-javaagent` argument so Mockito works across
  JDK 21–25 without dynamic self-attachment.
- **Run the service standalone:**
  ```bash
  ./mvnw spring-boot:run
  ```
  The service listens on port `8083`. Swagger UI: <http://localhost:8083/swagger-ui.html> (OpenAPI JSON at
  `/v3/api-docs`).

A development RSA pair is included as an ignored private key at `dev-keys/private.pem` and a public key at
`src/main/resources/keys/module1-public.pem`. To recreate it, run
`openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out dev-keys/private.pem` then
`openssl pkey -pubout -in dev-keys/private.pem -out src/main/resources/keys/module1-public.pem`. Never commit the
private key. Module 1's public key replaces the development public key in deployment via
`spring.security.oauth2.resourceserver.jwt.public-key-location`. Generate a local token with the test-scope
`DevTokenPrinter` helper (working directory `ledger`); tokens contain `userId`, `merchantId`, `role`, and
`permissions` claims.

The default file database is `../data/ledgerdb-v2`. It uses H2's default identifier casing so Liquibase can recognize
its changelog tables across restarts. Any earlier ignored `data/ledgerdb.mv.db` file is left untouched.

## API

| Method | Path                                       | Required authority                |
|--------|--------------------------------------------|-----------------------------------|
| POST   | `/api/v1/ledger/capture`                   | `LEDGER_POST` or platform admin   |
| POST   | `/api/v1/ledger/refund`                    | `LEDGER_POST` or platform admin   |
| POST   | `/api/v1/ledger/transactions/{id}/reverse` | platform admin                    |
| POST   | `/api/v1/ledger/payouts`                   | platform admin                    |
| POST   | `/api/v1/ledger/accounts`                  | `LEDGER_POST` or platform admin   |
| GET    | `/api/v1/ledger/accounts`                  | authenticated; scoped to merchant |
| GET    | `/api/v1/ledger/accounts/{id}`             | authenticated; owner or admin     |
| GET    | `/api/v1/ledger/accounts/{id}/balance`     | authenticated; owner or admin     |
| GET    | `/api/v1/ledger/accounts/{id}/statement`   | authenticated; owner or admin     |
| GET    | `/api/v1/ledger/reports/daily-summary`     | authenticated; owner or admin     |
| GET    | `/api/v1/ledger/reports/trial-balance`     | platform admin                    |

Money-moving POSTs require an `Idempotency-Key` (max 100 characters). Pagination defaults to 20 rows and caps at 100.

## Design decisions

- **Strategy:** `CaptureStrategy`, `RefundStrategy`, and `PayoutStrategy` define their own posting lines and validate
  debit/credit balance before touching accounts.
- **Factory:** `PostingStrategyFactory` selects a posting strategy by `TransactionType`.
- **Repository:** separates persistence and queries from business rules.
- **Adapter:** Spring Security validates RS256 JWTs; application services consume the normalized `CurrentUser`.
- **Concurrency-safe first-capture account creation:** `AccountService.createMerchantAccount` runs outside the posting
  `@Transactional` boundary (`LedgerPostingExecutor`), uses striped per-`(merchantId, currency)` synchronization and a
  `REQUIRES_NEW` transaction with `saveAndFlush`, and catches `DataIntegrityViolationException` to re-fetch the winning
  row. Valid concurrent first captures (distinct or identical references) succeed without caller retries and without
  holding two database connections per thread.
- **Atomic posting & locking:** `LedgerPostingExecutor` acquires pessimistic write locks on all affected account rows
  in ascending UUID order, re-checks idempotency and reversal state, verifies currency/status/non-negative merchant
  balance, then inserts the `JournalTransaction`, `JournalEntry` rows, and unique `PostingReference` in one transaction.
- **Immutable journal & reversals:** balances are computed from immutable `journal_entries` using `BigDecimal`
  (`DECIMAL(19,4)` in DB, 2-decimal `HALF_UP` API amounts). Reversals append opposite entries in a new transaction with
  a unique `reversal_of_id`; journal history is never edited.
- **Daily summary convention:** `totalCaptured` sums `CUSTOMER_CLEARING` debits for `CAPTURE` transactions,
  `totalFees` sums `PLATFORM_FEE_INCOME` credits for `CAPTURE` transactions, `totalRefunds` sums `CUSTOMER_CLEARING`
  credits for `REFUND` transactions, `totalPayouts` sums `PLATFORM_BANK` credits for `PAYOUT` transactions, and `net`
  is the merchant payable account's UTC-day movement (`CREDIT` minus `DEBIT`, so captures add `net`, refunds/payouts/
  capture-reversals subtract).
- **Safe correlation logging:** `CorrelationIdFilter` preserves or generates `X-Correlation-Id`, binds it to MDC,
  echoes it in the response header, and logs request method, path, and status without headers, tokens, or secrets.

## Known gaps and external dependencies

- **Module 1 key & authority assignment:** `src/main/resources/keys/module1-public.pem` is a development key until
  Module 1 publishes its production/shared public key; preventing ordinary merchant tokens from receiving `LEDGER_POST`
  is enforced by Module 1's token issuance.
- **Module 2 live integration:** REST endpoints, OpenAPI spec (`api-spec/ledger-openapi.json`), and sample payloads are
  tested inside `ledger/`, while end-to-end calls from a live Module 2 service remain outside this module.
- **Multi-instance deployment:** H2 is single-node for local development; in production, point the datasource at
  PostgreSQL while keeping the same database row locks and unique constraints.
- **Repository-wide controls:** Git history, PR approvals, and branch protection sit outside the `ledger/` module.
