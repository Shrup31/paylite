# ADR: Payment State and Fee Strategy

Status: Implemented

## Context

Payment operations must follow valid state transitions.
Fee calculation differs between payment methods.

## Decision

Use the State pattern for payment status transitions.

Supported states:

- CREATED
- AUTHORIZED
- CAPTURED
- FAILED
- CANCELLED
- PARTIALLY_REFUNDED
- REFUNDED

Illegal transitions return HTTP 409.

Use the Strategy pattern for fee calculation and Factory
selection for payment networks and fee calculators.

CARD uses 2 percent and UPI uses 0.5 percent.
Money is calculated with BigDecimal and HALF_UP rounding
to two decimal places.

## Consequences

Business rules remain separated from controllers.
New payment methods can be introduced through additional
strategies without changing existing fee implementations.