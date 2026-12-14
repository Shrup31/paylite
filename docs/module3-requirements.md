# PayLite Module 3: Wallet and Ledger Requirements

This file archives the Module 3 requirements for this project. It condenses the Module 3 sections of `PayLite Project Definition.docx` and the Module 3 reference PDFs supplied with the project. Requirements for Modules 1, 2, 4, and 5 are intentionally outside this record.

## Scope and ownership

Module 3 is a Java Spring Boot service that is the sole writer of ledger entries. It records what merchants are owed and keeps a complete, explainable history of simulated money movement. It does not move real money, calculate payment fees, store payment records, or read other modules' database tables. Module 2 supplies the gross amount, fee, and net amount when recording a capture or refund.

Ledger accounts represent balances, not users. Create one merchant payable account per merchant and currency, plus platform accounts for fee income and bank accounts. Keep each account in one currency (INR or USD). Use UUID identifiers, UTC timestamps, and `BigDecimal` for monetary values; do not use floating-point types.

## Required behavior

- **Capture:** post a balanced transaction with customer clearing debit for the gross amount, merchant payable credit for the net amount, and platform fee income credit for the fee.
- **Refund:** The platform retains its 2% fee. Debit merchant payable and credit customer clearing for the net amount supplied by Module 2. Reject postings that would make a merchant payable balance negative.
- **Payout:** allow a platform admin to transfer a merchant payable balance to a platform bank account. Payouts are simulated.
- **Idempotency:** money-moving POST requests require an idempotency key/reference. Replaying the same reference and request returns the first transaction without adding entries; reusing it for different content is an error.
- **Reversal:** reverse a transaction by creating opposite entries in a new transaction. Never edit or delete posted entries; do not reverse a transaction twice.
- **Balances and statements:** calculate balances from journal entries according to each account's normal balance. Provide account balances and paginated statements with date filtering.
- **Reports:** provide a trial balance whose debit and credit totals match, and a merchant daily summary derived from that day's ledger entries (captured, fees, refunds, and net movement).
- **Access control:** derive merchant identity from the verified JWT `merchantId` claim. Merchants can see only their own accounts and summaries; platform admins can access all accounts, statements, and the trial balance.

## Technical requirements

- Java with Spring Boot; run as an individual module with `mvn spring-boot:run`.
- H2 in PostgreSQL compatibility mode, Spring Data JPA/Hibernate, and Liquibase-managed schema.
- Use `@Transactional` for atomic posting of the journal transaction, entries, and posting reference.
- Coordinate concurrent postings with database-backed pessimistic account-row locks (or equivalent database coordination), locking multiple accounts in a stable order. Enforce uniqueness for posting references in the database.
- Verify RS256 JWTs using Module 1's configured public key; apply role and merchant-ownership checks.
- Validate requests, document APIs with Swagger UI, and return RFC 7807 Problem Details with a stable `code` field.
- Follow the shared API conventions: money stored as `DECIMAL(19,4)`, currency code included, and paginated lists use `page`, `size`, and `sort` with a consistent response shape.
- Use the Strategy pattern for capture, refund, and payout posting rules and a Factory to select a strategy. Document deliberate patterns and their rationale in the module README.
- Provide service-layer unit tests with JUnit 5 and Mockito and at least two MockMvc integration tests.

## Acceptance criteria

1. A capture of INR 1,000.00 with a fee of INR 20.00 creates balanced entries: customer clearing debit 1,000.00, merchant payable credit 980.00, fee income credit 20.00.
2. Repeating a capture, refund, or payout with the same idempotency key does not create a second transaction; changing the request under that key is rejected.
3. Fifty concurrent postings to one merchant produce the correct final balance, and simultaneous debits cannot overdraw the merchant account.
4. An unbalanced posting is rejected.
5. Reversing a transaction restores the affected balances through new opposite entries while preserving the original history.
6. The trial balance has equal debit and credit totals after postings.
7. The daily summary for a merchant and date agrees with the ledger entries for that date.
8. A merchant cannot access another merchant's accounts or summary; platform admin reporting remains available.

## User request for this repository

The user's request is to archive the requirements in this PayLite project for Module 3 only and make sure the project works properly. The project definition above supplies the Module 3 requirements; this section records the user's scope and does not introduce requirements for other modules.
