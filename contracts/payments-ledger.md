# Payments to Ledger Contract

Status: Implemented adapter; selected live integration scenarios verified.

## Operations

- POST /api/v1/ledger/capture
- POST /api/v1/ledger/refund

## Headers

- Authorization: Bearer <configured-access-token>
- Idempotency-Key
- X-Correlation-Id

Capture key: capture:<paymentId>
Refund key: refund:<refundId>

## Capture request example

```json
{
  "merchantId": "550e8400-e29b-41d4-a716-446655440000",
  "currency": "INR",
  "amount": 1000.00,
  "fee": 20.00,
  "net": 980.00,
  "description": "Payment capture"
}
```

## Refund request example

```json
{
  "merchantId": "550e8400-e29b-41d4-a716-446655440000",
  "currency": "INR",
  "amount": 400.00,
  "fee": 0.00,
  "net": 400.00,
  "description": "Payment refund"
}
```

Payments calculates fees. Ledger records transactions.

Platform fees are non-refundable under the current Payments policy.

Ledger must return a transactionId. Additional response fields
are accepted. Successful HTTP 200 and 201 responses are supported.

## Failure handling

Capture failure returns 503 and preserves AUTHORIZED status.
A retry uses the original idempotency key.

Refund failures preserve the pending reservation for recovery.
A retry uses the original refund idempotency key.

## Configuration

- PAYLITE_LEDGER_MODE: fake or real
- PAYLITE_LEDGER_BASE_URL
- PAYLITE_LEDGER_SERVICE_TOKEN: for the POC, an existing valid Module 1
  PLATFORM_ADMIN access JWT with explicit null merchantId (without the Bearer prefix).
  Retain the environment variable name and existing REST adapter. Keep the
  short-lived token in trusted backend configuration only; replace before expiry
  and restart Payments to reload it. Dedicated service identities are future work,
  not a POC prerequisite. The selected admin JWT may have other platform privileges.

## Pending agreement and verification

Confirm the configured JWT role, claims and permissions against Ledger, real endpoint compatibility,
merchant account availability, non-refundable fee handling and
retry behavior with the Ledger owner.

## Verified Live Scenarios - 14 December 2026

- Successful CARD payment capture through real Ledger.
- Successful partial refund through real Ledger.
- Refund failure followed by recovery using the original key.
- Successful completion of the remaining refund.
- Completed refund replay without creating another refund operation.

These results establish compatibility for the tested scenarios.
Comprehensive downstream failure testing remains pending.
