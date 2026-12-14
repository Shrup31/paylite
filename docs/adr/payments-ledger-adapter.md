# ADR: Ledger Integration Adapter

Status: Implemented; selected live scenarios verified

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

Comprehensive live authentication and transaction posting require verification
with the Ledger owner.

## Verification - 14 December 2026

Real Ledger capture, partial refund and refund recovery were
successfully exercised.

A failed refund operation was retried using its original
idempotency key and completed successfully.

These results verify the adapter for the tested scenarios.
They do not establish exhaustive Ledger failure coverage.
