# ADR: Payment Idempotency and Locking

Status: Implemented

## Context

Repeated and concurrent payment requests must not create
duplicate payments, captures or excessive refunds.

## Decision

Scope idempotency keys by merchant and operation.
Store request fingerprints and completed responses.

Use database uniqueness constraints to prevent duplicate
idempotency records.

Use pessimistic payment locking for state changes and refunds.

Persist authorization before attempting capture.
Use pending operation records to support recovery.

Allow only one unresolved refund reservation per payment.

Use stable operation identifiers when calling Ledger.

## Consequences

Completed requests can return their original responses.

Concurrent refunds are serialized for the same payment.

Ledger failures can be retried without intentionally creating
a new payment or refund operation.

Recovery depends on Ledger honoring its idempotency contract.