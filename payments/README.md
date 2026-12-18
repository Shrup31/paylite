# PayLite - Payments Module

## Overview

The Payments module manages payment initiation, confirmation,
cancellation, transaction history and refunds.

It supports CARD and UPI payments in INR and USD with merchant
isolation, fee calculation, idempotency, state management
and Ledger integration.

## Implemented Tasks

| Task | Description | Status |
|---|---|---|
| 1 | Payment initiation | Implemented |
| 2 | Payment confirmation and network simulation | Implemented |
| 3 | Payment state management | Implemented |
| 4 | Payment history and filtering | Implemented |
| 5 | Full and partial refunds | Implemented |
| 6 | Fee calculation and Ledger integration | Implemented |
| 7 | Internal invoice payment integration | Implemented |

## Technology Stack

- Java 25
- Spring Boot
- Spring Security
- Spring Data JPA
- H2 in PostgreSQL compatibility mode
- Liquibase
- Maven
- Springdoc OpenAPI and Swagger UI
- JUnit 5 and Mockito
- JaCoCo

## Prerequisites

- Java 25
- Maven or the provided Maven Wrapper
- Installed common-security dependency
- RSA public key compatible with Merchant Access JWTs

## Running Locally

Run the following commands from the repository root in PowerShell.

```powershell
$env:SERVER_PORT = "8082"
$env:PAYLITE_JWT_PUBLIC_KEY_LOCATION = "file:C:/paylite-task4/local-testing/public-key.pem"
$env:PAYLITE_LEDGER_MODE = "fake"

.\payments\mvnw.cmd -f payments/pom.xml spring-boot:run
```

Adjust the public key path for your environment.

The example uses port 8082. The default port is 8080.

- Swagger UI: http://localhost:8082/swagger-ui.html
- OpenAPI: http://localhost:8082/v3/api-docs

## Environment Variables

| Variable | Purpose |
|---|---|
| SERVER_PORT | Application port |
| PAYLITE_JWT_PUBLIC_KEY_LOCATION | RSA public key location |
| PAYLITE_LEDGER_MODE | fake or real Ledger mode |
| PAYLITE_LEDGER_BASE_URL | Required in real mode. Use the absolute HTTP(S) base URL of Ledger. |
| PAYLITE_LEDGER_SERVICE_TOKEN | Ledger authentication token |
| PAYLITE_INTERNAL_TOKEN | Internal invoice authentication token |

Secrets must never be committed to version control.

## Public API Endpoints

| Method | Endpoint | Permission |
|---|---|---|
| POST | /api/payments | PAYMENT_CREATE |
| POST | /api/payments/{paymentId}/confirm | PAYMENT_CREATE |
| POST | /api/payments/{paymentId}/cancel | PAYMENT_CANCEL |
| GET | /api/payments/{paymentId} | PAYMENT_READ |
| GET | /api/payments | PAYMENT_READ |
| POST | /api/payments/{paymentId}/refund | REFUND_CREATE |

Public endpoints require a valid Merchant Access JWT.

Merchant identity is derived from the authenticated JWT.
Merchants cannot access another merchant's payments.

## Internal Invoice API

| Method | Endpoint | Success Status |
|---|---|---|
| POST | /api/internal/payments/invoice/initiate | 201 |
| POST | /api/internal/payments/invoice/{paymentId}/confirm | 200 |
| POST | /api/internal/payments/invoice/confirm | 200 |

The combined endpoint initiates and confirms a payment.

Internal endpoints require X-Internal-Token.
JWT authentication is not required for these endpoints.

The invoice UUID must match the Idempotency-Key header.
The invoice number becomes the merchant reference.

Both services must use the same configured internal token.

## Request Headers

- Authorization: Bearer JWT for public endpoints
- X-Internal-Token for internal invoice endpoints
- Idempotency-Key for initiation, confirmation and refunds
- X-Correlation-Id for request correlation
- Content-Type: application/json for JSON requests

A correlation ID is generated when a valid one is not supplied.

## Payment Initiation

POST /api/payments

```json
{
  "amount": 1000.00,
  "currency": "INR",
  "method": "CARD",
  "merchantReference": "ORDER-001"
}
```

Successful initiation returns HTTP 201 with CREATED status.

## Payment Confirmation

POST /api/payments/{paymentId}/confirm

CARD request:

```json
{
  "card": {
    "number": "4111111111111111",
    "expiryMonth": 12,
    "expiryYear": 2035,
    "cvv": "123"
  }
}
```

UPI request:

```json
{
  "upi": {
    "upiId": "success@bank"
  }
}
```

The simulator supports success, insufficient funds,
declines and timeouts.

Successful confirmation captures the payment through Ledger.
A declined payment returns a FAILED business result.

The credentials above are synthetic test data only.

## Payment History

GET /api/payments

Supported query parameters:

- status
- fromDate
- toDate
- minAmount
- maxAmount
- page
- size
- sortBy
- sortDirection

Pagination is zero-based.
Default page size is 20 and maximum page size is 100.

Sorting fields: createdAt, amount and status.
Sorting directions: asc and desc.

The paginated response contains content, page, size,
totalElements, totalPages, first and last.

## Refunds

POST /api/payments/{paymentId}/refund

```json
{
  "amount": 400.00
}
```

Illustrative partial refund response:

```json
{
  "refundId": "11111111-1111-4111-8111-111111111111",
  "paymentId": "22222222-2222-4222-8222-222222222222",
  "amount": 400.00,
  "currency": "INR",
  "fee": 0.00,
  "netAmount": 400.00,
  "totalRefundedAmount": 400.00,
  "remainingRefundableAmount": 600.00,
  "paymentStatus": "PARTIALLY_REFUNDED",
  "createdAt": "2026-12-14T10:00:00Z"
}
```

Full and partial refunds are supported.

Concurrent requests cannot refund more than the original
payment amount.

Platform fees are non-refundable under the current policy.

## Payment States

| State | Description |
|---|---|
| CREATED | Payment initiated |
| AUTHORIZED | Authorized and awaiting capture |
| CAPTURED | Successfully captured |
| FAILED | Payment failed |
| CANCELLED | Payment cancelled |
| PARTIALLY_REFUNDED | Part of payment refunded |
| REFUNDED | Entire payment amount refunded |

Illegal state transitions return HTTP 409.

## Fee Calculation

| Method | Fee |
|---|---|
| CARD | 2% |
| UPI | 0.5% |

Monetary calculations use BigDecimal.
Fees use HALF_UP rounding to two decimal places.

Example CARD payment:

- Gross amount: INR 1000.00
- Platform fee: INR 20.00
- Merchant net amount: INR 980.00

## Design Patterns

### State Pattern

Separates payment transition rules into dedicated state classes.
Prevents invalid operations and centralizes transition rules.

### Strategy Pattern

Separates fee calculation by payment method.
Allows CARD and UPI fee rules to evolve independently.

### Factory Pattern

Selects payment network and fee calculation implementations
based on the payment method.

### Adapter Pattern

Provides fake and REST Ledger implementations through
the LedgerClient interface.

Allows independent development and testing without changing
payment business logic when real Ledger integration is enabled.

## Idempotency and Concurrency

- Keys are scoped by merchant and operation.
- Request fingerprints detect incompatible key reuse.
- Completed operations return stored responses on replay.
- Database uniqueness constraints prevent duplicate records.
- Pessimistic locking protects state changes and refunds.
- Only one unresolved refund reservation is allowed per payment.
- Stable operation identifiers are used for Ledger requests.

## Database

Payments uses an independent H2 database in PostgreSQL mode.

Liquibase manages database migrations.

The four main tables store payments, payment attempts,
idempotency records and refunds.

Monetary database columns use DECIMAL(19,4).

Payments does not directly access other modules' tables.

## Ledger Integration

Fake mode:

```powershell
$env:PAYLITE_LEDGER_MODE = "fake"
```

Real mode:

```powershell
$env:PAYLITE_LEDGER_MODE = "real"
$env:PAYLITE_LEDGER_BASE_URL = "http://localhost:8083"
$env:PAYLITE_LEDGER_SERVICE_TOKEN = "<valid-ledger-service-token>"
```

For a local Ledger on macOS or Linux, set these variables in the launcher
that starts Payments. Keep the existing service token configuration.

```sh
export PAYLITE_LEDGER_MODE=real
export PAYLITE_LEDGER_BASE_URL=http://127.0.0.1:8083
```

Restart Payments after changing the environment. The client appends the
capture or refund path. Leave credentials, query strings and fragments out
of the base URL. Payments sends its service token in `X-Internal-Token`,
which must match Ledger's `PAYLITE_LEDGER_INTERNAL_TOKEN`.

Ledger endpoints:

- POST /api/v1/ledger/capture
- POST /api/v1/ledger/refund

Stable operation keys:

- capture:<paymentId>
- refund:<refundId>

Capture failures preserve AUTHORIZED status for retry.

Refund failures preserve pending reservations for recovery.

Retries must use the original idempotency key.

## Security

- RS256 JWT authentication for public endpoints.
- Permission-based authorization.
- Merchant-level resource isolation.
- Shared-token authentication for internal endpoints.
- Bean Validation for request DTOs.
- Card number and expiry validation.
- Only the last four card digits are persisted.
- CVV is not persisted.
- Sensitive request logging and SQL logging are disabled.
- Correlation identifiers are propagated to Ledger.

## Error Handling

Errors use RFC 7807 Problem Details with stable error codes.

Illustrative response:

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "Illustrative invalid payment state error",
  "code": "INVALID_PAYMENT_STATUS",
  "correlationId": "example-correlation-id"
}
```

| Status | Meaning |
|---|---|
| 400 | Invalid request |
| 401 | Invalid or missing authentication |
| 403 | Insufficient permissions |
| 404 | Resource not found or not owned |
| 409 | State, idempotency or refund conflict |
| 503 | Ledger operation unavailable or unsuccessful |

A simulated decline is a business result, not a service outage.

## Testing

Run from the repository root:

```powershell
$env:PAYLITE_JWT_PUBLIC_KEY_LOCATION = "file:C:/paylite-task4/local-testing/public-key.pem"
$env:PAYLITE_LEDGER_MODE = "fake"

.\payments\mvnw.cmd -f payments/pom.xml clean verify
```

### Verified Results - 14 December 2026

| Test Suite | Passed |
|---|---|
| FeeCalculatorTest | 16 |
| PaymentFinalIntegrationTest | 3 |
| PaymentHistoryIntegrationTest | 5 |
| PaymentIdempotencyIntegrationTest | 5 |
| PaymentInvoiceIntegrationTest | 11 |
| PaymentRecoveryIntegrationTest | 5 |
| PaymentRefundIntegrationTest | 18 |
| PaymentRefundServiceTest | 12 |
| PaymentsApplicationTests | 1 |
| Total | 76 |

- Maven build: Successful
- Failures: 0
- Errors: 0
- Skipped: 0

### JaCoCo Coverage

| Metric | Coverage |
|---|---|
| Instruction | 81.98% |
| Branch | 60.32% |
| Line | 84.39% |
| Complexity | 64.84% |
| Method | 76.90% |
| Class | 94.12% |

Coverage report: target/site/jacoco/index.html

Captured test logs were inspected for synthetic full card
numbers, CVV, JWT, password and internal token exposure.

No matches were found by the audit patterns.
This does not establish exhaustive runtime log safety.

## Integration Verification

| Integration | Status |
|---|---|
| Merchant Access | 19 isolated compatibility checks passed |
| Ledger | Selected real capture, refund and retry scenarios verified |
| Invoices | 12 isolated Payments API checks passed |
| AI Assistant | 30 isolated Payments API checks passed |

Invoice and AI checks verify the Payments API side.
Complete consumer-to-Payments integration remains pending.

## Known Limitations and Pending Work

- Live Invoice integration depends on consumer implementation.
- Live AI integration depends on its REST adapter.
- Comprehensive Ledger failure testing remains pending.
- Unsuccessful Ledger operations currently map to HTTP 503.
- Refund reasons are not currently persisted.
- Payment history retrieves attempt information per payment.
- Final Payments-only Sonar verification remains pending.
- Standard sort parameter alignment requires team agreement.
- Signed webhooks and automated webhook retries are not implemented.

## Documentation

- [OpenAPI Specification](../api-spec/payments-openapi.json)
- [API Samples](../api-spec/samples)
- [HTTP Requests](../tools/payments-requests.http)
- [Payment Test Cards](../tools/payment-test-cards.md)
- [Ledger Contract](../contracts/payments-ledger.md)
- [Invoices Contract](../contracts/invoices-payments.md)
- [AI Assistant Contract](../contracts/ai-payments.md)
- [State and Strategy ADR](../docs/adr/payments-state-and-strategy.md)
- [Idempotency and Locking ADR](../docs/adr/payments-idempotency-and-locking.md)
- [Ledger Adapter ADR](../docs/adr/payments-ledger-adapter.md)
