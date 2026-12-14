# PayLite Shared Mock Datasets (`tools/`)

This directory holds the shared JSON mock datasets consumed by the PayLite AI Assistant (`ai-assistant/`) when backend clients are configured in `mock` mode (`PAYMENT_BACKEND=mock`, `LEDGER_BACKEND=mock`, `INVOICE_BACKEND=mock`).

## Consistent Test Merchant Identities

All three datasets share the same canonical UUID merchant identifiers:

| Merchant Label | `merchant_id` | Currencies |
|---|---|---|
| Merchant 1 (Acme Retail India) | `11111111-1111-4111-8111-111111111111` | `INR`, `USD` |
| Merchant 2 (Beacon Cloud Services) | `22222222-2222-4222-8222-222222222222` | `INR`, `USD` |
| Merchant 3 (Crest Digital Goods) | `33333333-3333-4333-8333-333333333333` | `INR` |

## Dataset Schemas & Cross-Module Relationships

### 1. `mock_payments.json` (Module 2 – Payments)
Contains two top-level keys:
- `payments`: Array of payment records (`payment_id`, `merchant_id`, `amount`, `currency`, `payment_method`, `status`, `merchant_reference`, `decline_code`, `card_last_four`, `platform_fee`, `created_at`, `updated_at`).
- `refunds`: Array of simulated refund records (`refund_id`, `payment_id`, `merchant_id`, `amount`, `currency`, `status`, `idempotency_key`, `reason`, `created_at`).

Supported payment statuses: `CREATED`, `AUTHORIZED`, `CAPTURED`, `FAILED`, `CANCELLED`, `PARTIALLY_REFUNDED`, `REFUNDED`.

### 2. `mock_ledger.json` (Module 3 – Wallet & Ledger)
Read-only ledger snapshot containing:
- `accounts`: Merchant currency accounts (`account_id`, `merchant_id`, `currency`, `available_balance`, `updated_at`).
- `transactions`: Ledger journal summary items (`transaction_id`, `merchant_id`, `reference_id`, `transaction_type` in `{CAPTURE, REFUND, PAYOUT}`, `amount`, `currency`, `debit`, `credit`, `description`, `created_at`).

For `CAPTURE` and `REFUND` transactions, `reference_id` matches the corresponding `payment_id` in `mock_payments.json`.

### 3. `mock_invoices.json` (Module 4 – Invoices & Payment Links)
Read-only invoice dataset containing:
- `invoices`: Merchant-owned invoices (`invoice_id`, `merchant_id`, `invoice_number`, `customer_name`, `customer_email`, `currency`, `items`, `subtotal`, `tax_amount`, `total_amount`, `status`, `due_date`, `payment_id`, `created_at`).

Supported invoice statuses: `DRAFT`, `SENT`, `PAID`, `OVERDUE`, `CANCELLED`. For `PAID` invoices, `payment_id` references a captured payment in `mock_payments.json`.

## Conventions

- **Money:** Represented as decimal strings (e.g., `"1500.00"`) and parsed into Python `Decimal` (never `float`).
- **Identifiers:** Canonical lowercase UUID strings.
- **Timestamps:** UTC ISO-8601 strings ending in `Z`.
- **Card Privacy:** Only masked last-4 digits (`card_last_four`) are stored; no PAN/CVV or secrets are included.
