# Invoices to Payments Contract

Status: Implemented in Payments; consumer agreement pending.

## Endpoints

| Method | Path | Success |
|---|---|---|
| POST | /api/internal/payments/invoice/initiate | 201 |
| POST | /api/internal/payments/invoice/{paymentId}/confirm | 200 |
| POST | /api/internal/payments/invoice/confirm | 200 |

The final endpoint combines initiation and confirmation.

## Headers

- X-Internal-Token: shared secret
- Idempotency-Key: invoice UUID
- X-Correlation-Id: request correlation identifier

The shared secret is configured using PAYLITE_INTERNAL_TOKEN.
It must never be committed.

## Required initiation fields

- invoiceId: UUID
- merchantId: UUID
- invoiceNumber: string
- amount: positive decimal
- currency: INR or USD
- method: CARD or UPI

Confirmation additionally requires the relevant card or UPI fields.

See api-spec/samples/invoice-payment.json for a test request.

## Confirmation response

```json
{
  "paymentId": "22222222-2222-4222-8222-222222222222",
  "status": "CAPTURED",
  "code": null
}
```

A declined payment returns FAILED with a failure code.

The invoice number becomes the payment merchant reference.
Payments owns payment status. Invoices owns invoice status.

Repeated requests must use the original invoice ID as their key.

## Pending integration

The Invoice consumer must supply invoiceNumber and the internal
authentication header. Confirm these fields with the Invoice owner.

Test successful payment, declined payment, replay, invalid token
and mismatched payment ID before declaring integration complete.