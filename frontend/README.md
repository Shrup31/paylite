# PayLite frontend

A standalone React + Vite + TypeScript + Tailwind CSS frontend for the five modules in the Dec 8 PayLite project definition. It calls the uploaded backend's existing endpoints and does not implement
accounting or payment rules itself. All payments use synthetic simulator credentials; never enter real card data.

## Quick start (Mac / IntelliJ terminal)

1. Extract this ZIP inside your existing PayLite repository so it creates `paylite/frontend/` (not another nested frontend folder).
2. Use Node.js 24 LTS (the build was verified with Node 24.24.0). Check `node -v` and `npm -v`; install Node if necessary.
3. From the root of PayLite:

```sh
cd frontend
npm ci
cp .env.example .env
npm run dev
```

Open http://localhost:5173 using the same hostname throughout your session. The access JWT stays in
memory. A path-scoped Secure, HttpOnly cookie lets the browser restore an eligible session after F5.
Allow Secure cookies on loopback or use HTTPS. Keep the frontend and proxy on the same origin.
The browser calls Merchant Access before rendering protected routes. A 401 requires sign-in and
connectivity failures show a retry option. Mutations are never automatically resent.

Every protected API action can update server activity. Concurrent requests share a check, and
requests in the next two seconds share the previous activity timestamp. No background timer renews
tokens. A local timer clears the UI at the idle or absolute deadline. The server remains authoritative.
Public payment links do not start a private session check. Do not use the protected request helper for
future automatic polling unless it is explicitly excluded from user activity.

The development proxy defaults to the following. Change the corresponding non-secret URL in `.env` if your port differs, then restart Vite.

| Backend         | URL                   | Proxy              |
|-----------------|-----------------------|--------------------|
| Merchant Access | http://127.0.0.1:8081 | /gateway/merchant  |
| Payments        | http://127.0.0.1:8082 | /gateway/payments  |
| Ledger          | http://127.0.0.1:8083 | /gateway/ledger    |
| Invoices        | http://127.0.0.1:8086 | /gateway/invoices  |
| AI Assistant    | http://127.0.0.1:8000 | /gateway/assistant |

No backend keys, passwords, database credentials, or service tokens belong in frontend configuration. Do not expose the dev server to the internet.

## Backends: startup checklist

Keep your existing backend launch configuration and module READMEs. Commands below assume each module runs from the PayLite repo root in a separate terminal. Compile each Java module with the JDK
version specified by its POM and install common-security first if the module README requires it. If using H2, beware database lifetime and preserving bootstrap identities across restarts.

1. Merchant Access: configure the existing RS256 signing keypair. Set `PAYLITE_JWT_PRIVATE_KEY_LOCATION` and `PAYLITE_JWT_PUBLIC_KEY_LOCATION` to secure file URIs as described in its README. Provision
   a local platform admin with `PAYLITE_BOOTSTRAP_ENABLED=true`, `PAYLITE_BOOTSTRAP_EMAIL`, `PAYLITE_BOOTSTRAP_PASSWORD` (operator-chosen 15+ characters, max 72 UTF-8 bytes). Remove bootstrap
   variables after provisioning. Run `cd merchant-access && mvn spring-boot:run`. Do not put actual passwords in terminal history or Git.
2. Ledger: set its public key location to the same public key, and `PAYLITE_LEDGER_INTERNAL_TOKEN` to a securely generated shared value known only to Ledger and Payments. Run
   `cd ledger && ./mvnw spring-boot:run` on 8083.
3. Payments: set the same public key location; run on port 8082 (e.g. `SERVER_PORT=8082`). Configure `PAYLITE_LEDGER_MODE=real`, `PAYLITE_LEDGER_BASE_URL=http://127.0.0.1:8083`, and
   `PAYLITE_LEDGER_SERVICE_TOKEN` to match Ledger's internal token. Also configure a separate `PAYLITE_INTERNAL_TOKEN` for the Invoices caller. Run `cd payments && mvn spring-boot:run`.
4. Configure Invoices with the same public key and `PAYLITE_INTERNAL_TOKEN` as Payments. Set `PAYLITE_PAYMENT_MODE=rest`, `PAYLITE_PAYMENT_BASE_URL=http://127.0.0.1:8082`, and
   `PAYLITE_PUBLIC_BASE_URL=http://127.0.0.1:5173`. Run `cd invoices && mvn spring-boot:run` on port 8086.
5. In `ai-assistant/`, use Python 3.12 and install `pip install -r requirements.txt`. Set `PAYLITE_JWT_PUBLIC_KEY_LOCATION` to the Merchant Access public key URI. Use
   the [assistant REST configuration](../ai-assistant/README.md#switching-from-mock-to-real-java-rest-apis) with `MCP_TRANSPORT=in_memory`. Follow the assistant README to cache the embedding and
   reranking models, then run `python -m scripts.ingest_documents` and `python -m uvicorn app.main:app --host 127.0.0.1 --port 8000`. Search policies works with the index alone. Send requires Ollama
   with the configured model.
6. Start the frontend as above.

## Demo sequence

* Register a business and copy its returned merchant UUID.
* Sign in as platform admin, open Merchants, approve that UUID, then create an INR account through Ledger operations (if none exists).
* Sign out and sign in as merchant admin. Create a test payment of INR 1000, choose the success card and confirm. Review the payment details. With working REST integration, inspect the merchant
  balance and statement. Fee amounts are displayed from backend data, not calculated locally.
* Create and send an invoice; copy/open its payment link, submit a simulator card or UPI scenario on the public checkout. Refresh invoice history after payment.
* Try a declined test payment and eligible refund. Platform admin can inspect trial balance, create payout and reverse a transaction.
* Ask the assistant for recent payments and compare them with the Payments page. A pending refund shows explicit confirm/cancel controls, and restored conversations with unavailable refund details
  cannot be confirmed through the UI.
* Test a staff account: Team, Ledger and admin links should be absent according to the actual seeded permissions.

## Screens and API coverage

| Area           | Frontend route                                                            | Contract-backed behavior                                                                      |
|----------------|---------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------|
| Auth           | /login, /register                                                         | register plus browser login, refresh, activity and logout                                     |
| Platform admin | /admin/merchants                                                          | approve/reject/suspend/reactivate by ID                                                       |
| Team           | /team                                                                     | create, list, update, disable                                                                 |
| Payments       | /payments, /payments/new, /payments/:paymentId                            | list/filter, create, confirm, cancel, refund, details                                         |
| Ledger         | /ledger, /ledger/accounts/:accountId, /ledger/summary                     | accounts, balance, paginated/date-filtered statement, daily report                            |
| Ledger admin   | /ledger/manage, /admin/trial-balance                                      | create account, payout, reversal, trial balance                                               |
| Invoices       | /invoices, /invoices/new, /invoices/:invoiceId, /invoices/:invoiceId/edit | list/filter/create/update/send/cancel/details, invoice number and PDF download                |
| Customer       | /pay/:token, /api/public/payment-links/:token                             | public invoice retrieval and simulator payment without JWT                                    |
| Assistant      | /assistant                                                                | policy search, chat, citations, tool summaries, conversation history, pending refund controls |
| Overview       | /dashboard                                                                | recent records and server balances, based on permissions                                      |

Role and permission guards derive from JWT claims for UI only. The backend validates JWTs and enforces ownership. Platform admins do not receive payment grants in the seed data; staff do not receive
LEDGER_READ or REFUND_CREATE. Internal Ledger capture/refund and internal payment endpoints are intentionally never called by React.

## Contracts and build

Frontend OpenAPI definitions live in `contracts`. The generated `src/types/*.ts` files come from openapi-typescript. Request/response DTO references use these types. When the team approves a changed
contract, copy its updated YAML into contracts and run:

```sh
npm run generate
npm test
npm run build
npm run preview
```

The source and types are bundled in dist/ by npm run build. Preview uses a local proxy for smoke testing; it is not a production web server. A real production host must serve the SPA with route
fallback and implement equivalent HTTPS API routing, server-side authorization and a strict public API path allowlist. Do not proxy internal payment/ledger endpoints or expose development AI.

## Integration notes

| Severity      | Observation                                                                                                                                                             | Required action                                                                                                                                                                                                                                                            |
|---------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Configuration | Payments default Ledger adapter is fake; Invoices default Payments adapter is fake.                                                                                     | Enable real/REST adapters only after keys and server tokens are configured. Never send internal credentials from a browser.                                                                                                                                                |
| UX/API gap    | Merchant Access has no list-merchants operation.                                                                                                                        | Admin enters registration UUID manually; add an approved listing endpoint if needed.                                                                                                                                                                                       |
| UX/API gap    | Invoice detail response has no payment URL and no dedicated get-link operation.                                                                                         | Copy the generated URL immediately after sending; use module email log to recover it. Consider an authorized link retrieval endpoint.                                                                                                                                      |
| UX/API gap    | Payment details omit total-refunded/remaining-refund amounts.                                                                                                           | Refund form uses backend validation; refund response shows remaining refundable amount.                                                                                                                                                                                    |
| Design        | Separate frontend development proxy, in-memory access JWT and HttpOnly refresh cookie, utility-first Tailwind base plus CSS for components, manual test-card scenarios. | These are deliberate local-first MVP choices. Browser reload restores a valid session. API requests include a correlation ID; idempotency keys persist for retry within one form until edits/success but not beyond a reload. Verify ambiguous writes before resubmitting. |

## Test commands

`npm test` runs API client unit tests with synthetic fetch responses (auth, refresh, idempotency, public checkout, unauthorized behavior). `npm run build` type-checks and generates a production
bundle.

Optional browser smoke test with mocked APIs: start `npm run dev` in one terminal. In another, install Python Playwright (`python -m pip install playwright`, `python -m playwright install chromium`)
and run `python scripts/smoke.py`. Set `CHROMIUM_PATH` if using a system browser. Test fixtures are synthetic, and the script never contacts real backends. See TEST-RESULTS.md for verification
performed before delivery.

Run `python scripts/live_modules.py` against a disposable local stack with Vite at 127.0.0.1:5173. Supply the local platform administrator credentials via `PAYLITE_BOOTSTRAP_EMAIL` and
`PAYLITE_BOOTSTRAP_PASSWORD` in the test process. This creates synthetic records and verifies PDF download, checkout, the ledger credit and indexed policy search. Use the default tax and fee rates.
