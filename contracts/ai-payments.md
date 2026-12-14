# AI Assistant to Payments Contract

Status: Payments endpoints implemented; consumer integration pending.

## Endpoints

- GET /api/payments/{paymentId}
- GET /api/payments
- POST /api/payments/{paymentId}/refund

## Authentication

Use the authenticated merchant's JWT.

Payment reads require PAYMENT_READ.
Refund creation requires REFUND_CREATE.

Merchant identity is derived from the JWT, not a caller-supplied
merchant ID.

Refund requests require an Idempotency-Key header.

## History parameters

- status
- fromDate
- toDate
- minAmount
- maxAmount
- page: zero-based
- size: default 20, maximum 100
- sortBy: createdAt, amount or status
- sortDirection: asc or desc

## Consumer field mapping

| Payments JSON | AI field |
|---|---|
| paymentId | payment_id |
| merchantId | merchant_id |
| method | payment_method |
| merchantReference | merchant_reference |
| failureReason | decline_code |
| cardLastFour | card_last_four |
| fee | platform_fee |
| createdAt | created_at |
| updatedAt | updated_at |
| content | items |
| size | limit |
| totalElements | total_items |
| totalPages | total_pages |

Convert AI one-based page numbers to Payments zero-based numbers.

## Refund

Request:

```json
{
  "amount": 400.00
}
```

Payments returns refundId, paymentId, amount, currency, fee,
netAmount, totalRefundedAmount, remainingRefundableAmount,
paymentStatus and createdAt.

The AI adapter must map the response to its own refund schema.
A refund reason is not currently persisted by Payments.

The AI Assistant must obtain user confirmation before submitting
a refund.

## Pending verification

Confirm field mapping, refund response conversion, merchant
isolation and decline-code handling with the AI owner.