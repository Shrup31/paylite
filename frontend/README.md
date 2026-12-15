# PayLite frontend

A standalone React + Vite + TypeScript + Tailwind CSS frontend for the five modules in the Dec 8 PayLite project definition. It calls the uploaded backend's existing endpoints and does not implement accounting or payment rules itself. All payments use synthetic simulator credentials; never enter real card data.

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

Open http://localhost:5173. On every browser reload, sign in again; tokens are intentionally kept in memory rather than localStorage. The client rotates refresh tokens before expiry while the tab remains open. It logs out after a 401 and does not automatically resend mutations.

The development proxy defaults to the following. Change the corresponding non-secret URL in `.env` if your port differs, then restart Vite.

| Backend | URL | Proxy |
|---|---|---|
| Merchant Access | http://127.0.0.1:8081 | /gateway/merchant |
| Payments | http://127.0.0.1:8082 | /gateway/payments |
| Ledger | http://127.0.0.1:8083 | /gateway/ledger |
| Invoices | http://127.0.0.1:8086 | /gateway/invoices |
| AI Assistant | http://127.0.0.1:8000 | /gateway/assistant |

No backend keys, passwords, database credentials, or service tokens belong in frontend configuration. Do not expose the dev server to the internet.

## Backends: startup checklist

Keep your existing backend launch configuration and module READMEs. Commands below assume each module runs from the PayLite repo root in a separate terminal. Compile each Java module with the JDK version specified by its POM and install common-security first if the module README requires it. If using H2, beware database lifetime and preserving bootstrap identities across restarts.

1. Merchant Access: configure the existing RS256 signing keypair. Set `PAYLITE_JWT_PRIVATE_KEY_LOCATION` and `PAYLITE_JWT_PUBLIC_KEY_LOCATION` to secure file URIs as described in its README. Provision a local platform admin with `PAYLITE_BOOTSTRAP_ENABLED=true`, `PAYLITE_BOOTSTRAP_EMAIL`, `PAYLITE_BOOTSTRAP_PASSWORD` (operator-chosen 15+ characters, max 72 UTF-8 bytes). Remove bootstrap variables after provisioning. Run `cd merchant-access && mvn spring-boot:run`. Do not put actual passwords in terminal history or Git.
2. Ledger: set its public key location to the same public key, and `PAYLITE_LEDGER_INTERNAL_TOKEN` to a securely generated shared value known only to Ledger and Payments. Run `cd ledger && ./mvnw spring-boot:run` on 8083.
3. Payments: set the same public key location; run on port 8082 (e.g. `SERVER_PORT=8082`). Configure `PAYLITE_LEDGER_MODE=real`, `PAYLITE_LEDGER_BASE_URL=http://127.0.0.1:8083`, and `PAYLITE_LEDGER_SERVICE_TOKEN` to match Ledger's internal token. Also configure a separate `PAYLITE_INTERNAL_TOKEN` for the Invoices caller. Run `cd payments && mvn spring-boot:run`.
4. Invoices: configure matching public key, `SERVER_PORT=8086`, `PAYLITE_PAYMENT_BASE_URL=http://127.0.0.1:8082` and **`PAYLITE_PAYMENT_MODE=rest`** when its internal-token blocker below is fixed. Before then use `fake` for an isolated invoice demo. Set `PAYLITE_PUBLIC_BASE_URL=http://localhost:5173` for browser links; both /pay/:token and /api/public/payment-links/:token are React checkout routes. Run `cd invoices && mvn spring-boot:run`.
5. AI: **local synthetic demo only on the uploaded code**. Its dev auth provider is not merchant JWT authentication. In `ai-assistant/`, create/activate the venv, install `pip install -r requirements.txt`, ingest policy documents as described in that module's README and configure the model/vector index. Keep `PAYMENT_BACKEND=mock`, `LEDGER_BACKEND=mock`, `INVOICE_BACKEND=mock`, `USE_MOCK_BACKEND=true` until the module owner implements and verifies authentication. Start `python -m uvicorn app.main:app --host 127.0.0.1 --port 8000`. Do not expose this service or use real merchant data. Later, after the auth fix, configure REST backends and `INVOICES_API_URL=http://localhost:8086` rather than the default 8084.
6. Start the frontend as above.

## Demo sequence

* Register a business and copy its returned merchant UUID.
* Sign in as platform admin, open Merchants, approve that UUID, then create an INR account through Ledger operations (if none exists).
* Sign out and sign in as merchant admin. Create a test payment of INR 1000, choose the success card and confirm. Review the payment details. With working REST integration, inspect the merchant balance and statement. Fee amounts are displayed from backend data, not calculated locally.
* Create and send an invoice; copy/open its payment link, submit a simulator card or UPI scenario on the public checkout. Refresh invoice history after payment.
* Try a declined test payment and eligible refund. Platform admin can inspect trial balance, create payout and reverse a transaction.
* Run the assistant in local mock-only mode; ask a policy question and inspect citations. A pending refund shows explicit confirm/cancel controls, and restored conversations with unavailable refund details cannot be confirmed through the UI.
* Test a staff account: Team, Ledger and admin links should be absent according to the actual seeded permissions.

## Screens and API coverage

| Area | Frontend route | Contract-backed behavior |
|---|---|---|
| Auth | /login, /register | register/login/refresh/logout |
| Platform admin | /admin/merchants | approve/reject/suspend/reactivate by ID |
| Team | /team | create, list, update, disable |
| Payments | /payments, /payments/new, /payments/:paymentId | list/filter, create, confirm, cancel, refund, details |
| Ledger | /ledger, /ledger/accounts/:accountId, /ledger/summary | accounts, balance, paginated/date-filtered statement, daily report |
| Ledger admin | /ledger/manage, /admin/trial-balance | create account, payout, reversal, trial balance |
| Invoices | /invoices, /invoices/new, /invoices/:invoiceId, /invoices/:invoiceId/edit | list/filter/create/update/send/cancel/details |
| Customer | /pay/:token, /api/public/payment-links/:token | public invoice retrieval and simulator payment without JWT |
| Assistant | /assistant | chat, citations, tool summaries, conversation history, pending refund controls |
| Overview | /dashboard | recent records and server balances, based on permissions |

Role and permission guards derive from JWT claims for UI only. The backend validates JWTs and enforces ownership. Platform admins do not receive payment grants in the seed data; staff do not receive LEDGER_READ or REFUND_CREATE. Internal Ledger capture/refund and internal payment endpoints are intentionally never called by React.

## Contracts and build

The five uploaded YAML files are copied unchanged into `contracts`. The generated `src/types/*.ts` files come from openapi-typescript. Request/response DTO references use these types. When the team approves a changed contract, copy its updated YAML into contracts and run:

```sh
npm run generate
npm test
npm run build
npm run preview
```

The source and types are bundled in dist/ by npm run build. Preview uses a local proxy for smoke testing; it is not a production web server. A real production host must serve the SPA with route fallback and implement equivalent HTTPS API routing, server-side authorization and a strict public API path allowlist. Do not proxy internal payment/ledger endpoints or expose development AI.

## Integration blockers and decisions from the inspected 2026-12-16 snapshot

| Severity | Observation | Required action |
|---|---|---|
| Blocking | Invoices uses mode `rest` (not `real`), but its RestPaymentClient does not send the X-Internal-Token required by InternalPaymentController in Payments. | Module 4 and Module 2 owners must agree on a shared server-only token and attach it in the Invoice REST client. Otherwise invoice checkout in REST mode returns service-unavailable. Fake mode is not end-to-end accounting. |
| Blocking | AI chat router has no JWT authentication; app uses DevAuthContextProvider for a fixed identity. The JWT handler is not implemented in the snapshot. | Module 5 owner must validate RS256 issuer/audience and expiry, bind merchant claims and enforce permissions before enabling REST calls. Do not use live merchant information with the current assistant. |
| Configuration | Invoice OpenAPI server advertises 8084, application config uses 8086. AI invoice client also defaults to 8084. | Frontend defaults to 8086; coordinate contract/config and update AI URL. |
| Configuration | Payments default Ledger adapter is fake; Invoices default Payments adapter is fake. | Enable real/REST adapters only after keys and server tokens are configured. Never send internal credentials from a browser. |
| UX/API gap | Merchant Access has no list-merchants operation. | Admin enters registration UUID manually; add an approved listing endpoint if needed. |
| UX/API gap | Invoice detail response has no payment URL and no dedicated get-link operation. | Copy the generated URL immediately after sending; use module email log to recover it. Consider an authorized link retrieval endpoint. |
| UX/API gap | Payment details omit total-refunded/remaining-refund amounts. | Refund form uses backend validation; refund response shows remaining refundable amount. |
| Design | Separate frontend development proxy, memory-only auth, utility-first Tailwind base plus CSS for components, manual test-card scenarios. | These are deliberate local-first MVP choices. Browser reload requires login again. API requests include a correlation ID; idempotency keys persist for retry within one form until edits/success but not beyond a reload. Verify ambiguous writes before resubmitting. |
| Scope | Full backend live integration was not executed here. | Run the demo sequence against the actual services with the module owners after the blockers are fixed. |

## Test commands

`npm test` runs API client unit tests with synthetic fetch responses (auth, refresh, idempotency, public checkout, unauthorized behavior). `npm run build` type-checks and generates a production bundle.

Optional browser smoke test with mocked APIs: start `npm run dev` in one terminal. In another, install Python Playwright (`python -m pip install playwright`, `python -m playwright install chromium`) and run `python scripts/smoke.py`. Set `CHROMIUM_PATH` if using a system browser. Test fixtures are synthetic, and the script never contacts real backends. See TEST-RESULTS.md for verification performed before delivery.

## Git

From PayLite root, review `git status` and stage only the frontend:
```sh
git add frontend/
git diff --cached --stat
git commit -m "feat(frontend): add PayLite merchant workspace"
git push -u origin HEAD
```
Use your team's agreed feature branch and PR review into develop. No backend sources are included or modified.
