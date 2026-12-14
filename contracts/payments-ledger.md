# Payments to Ledger Contract

Status: Implemented adapter; live integration pending.

## Operations

- POST /api/v1/ledger/capture
- POST /api/v1/ledger/refund

## Headers

- Authorization: Bearer <service-token>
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
- PAYLITE_LEDGER_SERVICE_TOKEN

## Pending agreement and verification

Confirm service-token permissions, real endpoint compatibility,
merchant account availability, non-refundable fee handling and
retry behavior with the Ledger owner.

No live integration success is claimed by this document.