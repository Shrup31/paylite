# PayLite Ledger (Module 3)

## What it does

Owns merchant payable accounts, append-only double-entry journal postings, calculated balances, account statements,
reversals, and ledger reports. It stores no card data and reads no other module's tables. H2 runs in PostgreSQL
compatibility mode; Liquibase owns the `ledger` schema.

## How to run

Requires JDK 21 and Maven. From this folder run `mvn spring-boot:run` (or `./mvnw spring-boot:run` after Maven Wrapper
properties are available). The service listens on port 8083. Swagger UI: <http://localhost:8083/swagger-ui.html>.

A development RSA pair is included as an ignored private key at `dev-keys/private.pem` and a public key at
`src/main/resources/keys/module1-public.pem`. To recreate it, run
`openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out dev-keys/private.pem` then
`openssl pkey -pubout -in dev-keys/private.pem -out src/main/resources/keys/module1-public.pem`. Never commit the
private key. Module 1's public key replaces the development public key in deployment. Generate a local token with the
test-scope `DevTokenPrinter` helper (working directory `ledger`); tokens contain `userId`, `merchantId`, `role`, and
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

- **Strategy:** capture, refund, and payout define their own posting lines.
- **Factory:** selects a posting strategy by transaction type.
- **Repository:** separates persistence and queries from business rules.
- **Adapter:** Spring Security validates RS256 JWTs; application services consume the normalized `CurrentUser`.
- Balances are computed from immutable journal entries; no balance column is maintained.
- Posting locks account rows in UUID order with pessimistic write locks, validates balance and currency, then inserts
  the transaction, entries, and unique posting reference in one transaction.
- Idempotency uses the posting reference as a unique key. Reversals add opposite entries in a new transaction and set
  `reversal_of_id`; journal history is never edited.
- The daily summary's `net` is the merchant account's UTC-day movement (credits minus debits); payouts are negative
  movement.

## Known gaps

A first capture for a new merchant can race while creating its payable account; retrying succeeds. Module 2 integration
awaits the shared OpenAPI contract. The public key in this checkout is a development key until Module 1 publishes its
key. H2 is single-node; account locks are database row locks and the same design can use PostgreSQL.
