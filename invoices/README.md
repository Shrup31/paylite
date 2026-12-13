# Module 4: Invoices and Payment Links

Spring Boot service for merchant-owned invoices and public payment links. Invoices own customer and line-item details; payment attempts are delegated to Module 2.

## Run and test

Requires Java 17 and Maven. The service uses H2 in PostgreSQL mode and applies its schema with Liquibase.

```powershell
cd invoices
mvn spring-boot:run
mvn test
```

By default, the service uses an in-memory H2 database, a fake payment adapter, and the public Frankfurter exchange-rate API. Swagger UI is available at `http://localhost:8084/swagger-ui.html`.

Private endpoints require a Module 1 RS256 JWT with a UUID `merchantId` claim and one of the `permissions` values listed below. Configure `PAYLITE_JWT_PUBLIC_KEY_LOCATION` to the PEM-encoded RSA public-key resource or file location. If no key is configured, the application starts, but private endpoints reject all tokens. No private signing key is stored here.

## API

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/invoices` | Create a draft invoice |
| `GET` | `/api/invoices` | List this merchant's invoices; filter by `status`, `customer`, `dueFrom`, `dueTo`; paginate with `page`, `size`, `sortBy`, `sortDirection` |
| `GET` | `/api/invoices/{invoiceId}` | View this merchant's invoice |
| `PUT` | `/api/invoices/{invoiceId}` | Edit a draft invoice |
| `POST` | `/api/invoices/{invoiceId}/send` | Send the invoice and create a public payment link |
| `POST` | `/api/invoices/{invoiceId}/cancel` | Cancel an unpaid invoice |
| `GET` | `/api/public/payment-links/{token}` | View the public invoice page |
| `POST` | `/api/public/payment-links/{token}/payments` | Pay via the configured Module 2 adapter |

Private API permissions: `INVOICE_CREATE`, `INVOICE_READ`, `INVOICE_UPDATE`, `INVOICE_SEND`, and `INVOICE_CANCEL`. Set the claims to the shared Module 1 contract before integration.

For local fake payments, `4111111111111111` succeeds; other card numbers are declined. The fake UPI success ID is `success@paylite`. These values are simulator fixtures, not card-processing logic; the real Module 2 adapter owns card checks. Set `PAYLITE_PAYMENT_MODE=rest` and `PAYLITE_PAYMENT_BASE_URL` to use Module 2's `/api/internal/payments/invoice/confirm` adapter. It sends `Idempotency-Key: <invoice UUID>`.

## Design and money rules

- **Builder:** `Invoice.Builder` creates an invoice only with calculated totals and at least one item, keeping construction consistent.
- **State:** `InvoiceStatus` implements state-specific transitions; invalid edits, sends, cancellations, or payments return a conflict.
- **Adapter:** `PaymentClient`, `EmailSender`, and `ExchangeRateClient` isolate other services and local implementations.
- Money uses `BigDecimal`, 2-decimal `HALF_UP` invoice rounding, and `DECIMAL(19,4)` persistence. Unit prices are multiplied by quantity and rounded to two decimals; tax is a flat 18% of subtotal and rounded to two decimals.
- Payment-link tokens are generated with `SecureRandom`; only SHA-256 token hashes are persisted. Email logs redact link tokens.
- Merchant reads are scoped using the authenticated token's `merchantId`. Public payment responses intentionally omit merchant ID and customer email.
- Exchange rates are cached for one hour. If the external rate API fails, the last stored rate is used and the response sets `exchangeRateWarning`; without a stored USD rate, `totalInr` is null with the warning set.
- `X-Correlation-Id` is generated when absent and returned on the response. Errors use RFC 7807 problem details with a stable `code`.

## Known gaps

H2 is in-memory for the POC. Email delivery and payment processing are simulated by default; configure the adapters for team integration. There is no PDF download, scheduled overdue job, partial payment, or exchange-rate API retry policy.
