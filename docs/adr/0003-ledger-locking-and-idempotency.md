# ADR 0003: Ledger locking and idempotency

## Context

Concurrent postings may spend the same merchant balance or submit the same payment more than once. Journal history must
remain auditable and immutable.

## Decision

Lock all accounts affected by a posting with database pessimistic write locks in sorted UUID order. In the same
transaction, verify the posting reference, check balance and currency invariants, and persist a transaction, entries,
and uniquely constrained posting reference. Represent reversals as a new transaction with opposite entries and a unique
`reversal_of_id`.

## Consequences

Concurrent postings against an account serialize at the database. The unique reference constraint protects idempotency
across concurrent requests and application instances. Locks are database-dependent and suited to PostgreSQL; H2 provides
local development behavior. New merchant account creation on the first capture remains a race and may require a retry.
