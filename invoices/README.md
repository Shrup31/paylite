# Module 4: Invoices and Payment Links

Spring Boot service for merchant-owned invoices and public payment links. Invoices maintain customer details, invoice numbers, line items, pricing, tax calculations, and payment status. Payment processing is delegated to Module 2 through the payment adapter.

## Run and Test

**Requirements:** Java 17 and Maven.

The default `postgres` profile connects to the `invoices` schema in `localhost:5432/paylite` as `paylite_invoices`. Set `PAYLITE_PG_PASSWORD` for that role, then run the service from the PayLite project root:

```powershell
cd invoices
mvn spring-boot:run
```

The invoice service runs on port **8086** by default.

To execute the module tests:

```powershell
mvn test
```

To clean and run all tests:

```powershell
mvn clean test
```

The integration test uses in-memory H2. To run locally with H2, use `mvn spring-boot:run "-Dspring-boot.run.profiles=h2"`. Liquibase applies migrations for both profiles.

By default, the service uses a fake payment adapter and the configured exchange-rate API.

Swagger UI:

`http://localhost:8086/swagger-ui.html`

## Authentication

Private endpoints require a Module 1 RS256 JWT containing a UUID `merchantId` claim and the required permissions.

Configure `PAYLITE_JWT_PUBLIC_KEY_LOCATION` with the PEM-encoded RSA public-key resource or file location.

If no public key is configured, the application can start, but private endpoints reject authentication tokens.

No private signing key is stored in this module.

## API Endpoints

| Method | Endpoint | Purpose |
|---|---|---|
| POST | `/api/invoices` | Create a draft invoice |
| GET | `/api/invoices` | List merchant invoices with filtering and pagination |
| GET | `/api/invoices/{invoiceId}` | Retrieve invoice details |
| PUT | `/api/invoices/{invoiceId}` | Update a draft invoice |
| POST | `/api/invoices/{invoiceId}/send` | Send invoice and initiate payment-link creation |
| POST | `/api/invoices/{invoiceId}/cancel` | Cancel an unpaid invoice |
| GET | `/api/invoices/{invoiceId}/pdf` | Generate and download invoice PDF |
| GET | `/api/public/payment-links/{token}` | Retrieve public invoice details using a payment-link token |
| POST | `/api/public/payment-links/{token}/payments` | Initiate payment through the configured payment adapter |

### Invoice Listing

The invoice listing endpoint supports:

- Filtering by `status`, `customer`, `dueFrom`, and `dueTo`.
- Pagination using `page` and `size`.
- Sorting using `sortBy` and `sortDirection`.

### Required Permissions

Private API permissions:

- `INVOICE_CREATE`
- `INVOICE_READ`
- `INVOICE_UPDATE`
- `INVOICE_SEND`
- `INVOICE_CANCEL`

These permissions must follow the shared Module 1 authentication contract.

## Invoice Number Generation

Each invoice receives a unique invoice number automatically during creation.

- Invoice numbers use the `INV-` prefix.
- A UUID-based value is generated for uniqueness.
- The invoice number is persisted in the database.
- The invoice number is also passed to the payment integration when initiating invoice payments.

A database uniqueness constraint prevents duplicate invoice numbers.

## Invoice Pricing and Database

- `Invoice.Builder` constructs invoices using calculated totals and at least one invoice item.
- `InvoicePricingCalculator` calculates subtotal, tax, and total.
- Money calculations use `BigDecimal`.
- Invoice amounts use two-decimal `HALF_UP` rounding.
- Unit prices are multiplied by quantity.
- Tax is calculated at a flat 18% of the subtotal.
- Database monetary values use `DECIMAL(19,4)`.
- Liquibase manages invoice table creation and schema updates.
- Invoice and invoice-item records are persisted through Spring Data JPA and Hibernate.

## Payment Links and Payment Integration

- Payment-link tokens are generated using `SecureRandom`.
- Only SHA-256 hashes of payment-link tokens are stored in the database.
- The original token is used for the public payment-link workflow.
- Public endpoints validate the token before returning invoice information or initiating payment.
- Public responses intentionally omit merchant ID and customer email.
- Module 4 delegates payment processing to Module 2 through `PaymentClient`.
- The REST adapter uses `/api/internal/payments/invoice/confirm`.
- The payment request includes an invoice number and an idempotency key.
- Invoice payment status is updated based on the payment result.

For REST-based payment integration, configure:

```properties
PAYLITE_PAYMENT_MODE=rest
PAYLITE_PAYMENT_BASE_URL=<module-2-base-url>
```

The integration also uses the configured internal token and correlation ID.

For local development, the fake payment adapter can simulate successful and declined payments.

## PDF Generation

Module 4 supports invoice PDF generation through `InvoicePdfService`.

The PDF endpoint is:

```http
GET /api/invoices/{invoiceId}/pdf
```

- Generates a PDF representation of the invoice.
- Returns the PDF as an `application/pdf` response.
- Uses the invoice ID to retrieve the requested invoice.

## Design and Additional Features

- **Builder:** `Invoice.Builder` maintains consistent invoice construction.
- **State Management:** `InvoiceStatus` controls valid invoice state transitions.
- **Payment Adapter:** `PaymentClient` separates invoice processing from payment implementation.
- **Email Adapter:** `EmailSender` isolates email-related operations.
- **Exchange Rate Adapter:** `ExchangeRateClient` isolates external exchange-rate access.
- **Security:** Merchant invoice access is scoped using the authenticated JWT's `merchantId`.
- **Correlation ID:** `X-Correlation-Id` is generated when absent and returned in the response.
- **Error Handling:** Errors use RFC 7807 problem details with a stable error code.
- **Exchange Rate Caching:** Exchange rates are cached for one hour. If the external API fails, the last stored rate is used when available.




## Known Gaps and Integration Notes

- The optional H2 profile loses its data on shutdown.
- Email delivery and payment processing use simulated implementations by default.
- Full end-to-end payment integration with Module 2 remains to be verified.
- The PDF endpoint has been implemented; independent end-to-end PDF download verification remains pending.
- There is no scheduled overdue-invoice job, partial-payment functionality, or exchange-rate API retry policy.
