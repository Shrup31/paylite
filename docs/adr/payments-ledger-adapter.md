# ADR: Ledger Integration Adapter

Status: Implemented; live verification pending

## Context

Payments must operate independently during development while
Ledger is responsible for recording financial transactions.

## Decision

Use the LedgerClient interface with fake and REST implementations.

Select the implementation through configuration.

The fake returns deterministic transaction identifiers.

The REST implementation sends merchant identity, currency,
gross amount, fee and net amount to Ledger.

Use connection and read timeouts, stable idempotency keys
and correlation identifiers.

Service credentials are supplied through environment variables.

## Consequences

Payments can be tested without running Ledger.

The real adapter can be enabled without changing payment
business logic.

A failed capture call leaves the payment AUTHORIZED for retry.

Live authentication and transaction posting require verification
with the Ledger owner.