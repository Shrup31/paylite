import { useState } from "react";
import {
  BrowserRouter,
  Routes,
  Route,
  NavLink,
  Outlet,
  Navigate,
  Link,
} from "react-router-dom";
import {
  AuthProvider,
  Guard,
  useAuth,
  Panel,
  Heading,
  Load,
  useLoad,
  Table,
  money,
  Badge,
  ErrorNote,
} from "./common";
import { request, type Ledger, type Payment, type Invoice } from "./api";
import { Login, Register, MerchantAdmin, Team } from "./merchant";
import { Payments, NewPayment, PaymentDetail } from "./payments";
import { Accounts, Account, Summary, Trial, LedgerManage } from "./ledger";
import {
  Invoices,
  NewInvoice,
  EditInvoice,
  InvoiceDetail,
  Checkout,
} from "./invoices";
import { Chat } from "./assistant";
const menu = [
  { name: "Overview", path: "/dashboard", icon: "▦" },
  {
    name: "Payments",
    path: "/payments",
    icon: "▤",
    permission: "PAYMENT_READ",
  },
  {
    name: "Invoices",
    path: "/invoices",
    icon: "▧",
    permission: "INVOICE_READ",
  },
  {
    name: "Wallet & ledger",
    path: "/ledger",
    icon: "▱",
    permission: "LEDGER_READ",
  },
  {
    name: "Daily summary",
    path: "/ledger/summary",
    icon: "▥",
    permission: "LEDGER_READ",
  },
  {
    name: "Team",
    path: "/team",
    icon: "♙",
    permission: "USER_MANAGE",
    role: "MERCHANT_ADMIN",
  },
  {
    name: "AI assistant",
    path: "/assistant",
    icon: "✧",
    permission: "ASSISTANT_USE",
  },
  {
    name: "Merchants",
    path: "/admin/merchants",
    icon: "◇",
    permission: "MERCHANT_APPROVE",
    role: "PLATFORM_ADMIN",
  },
  {
    name: "Trial balance",
    path: "/admin/trial-balance",
    icon: "≡",
    permission: "TRIAL_BALANCE_READ",
    role: "PLATFORM_ADMIN",
  },
  {
    name: "Ledger operations",
    path: "/ledger/manage",
    icon: "⊕",
    role: "PLATFORM_ADMIN",
  },
];
function Layout() {
  const { user, can, leave } = useAuth();
  const [open, setOpen] = useState(false),
    [error, setError] = useState<unknown>(null);
  return (
    <div className="shell">
      <aside className={"sidebar " + (open ? "open" : "")}>
        <Link className="brand" to="/dashboard">
          Pay<span>Lite</span>
        </Link>
        <span className="sidebar-label">WORKSPACE</span>
        <nav>
          {menu
            .filter(
              (m) =>
                (!m.permission || can(m.permission)) &&
                (!m.role || m.role === user?.role),
            )
            .map((m) => (
              <NavLink
                key={m.path}
                to={m.path}
                end={m.path === "/ledger" || m.path === "/dashboard"}
                onClick={() => setOpen(false)}
              >
                <span aria-hidden="true">{m.icon}</span>
                {m.name}
              </NavLink>
            ))}
        </nav>
        <div className="sidebar-bottom">
          PayLite sandbox
          <br />
          <small>No real money moves</small>
        </div>
      </aside>
      <div className="workspace">
        <header className="topbar">
          <button
            className="mobile-toggle"
            onClick={() => setOpen(!open)}
            aria-label="Toggle menu"
          >
            ☰
          </button>
          <span className="env">● Test environment</span>
          <div className="top-actions">
            <span className="role">{user?.role.replaceAll("_", " ")}</span>
            <button onClick={() => leave().catch(setError)}>Sign out</button>
          </div>
        </header>
        <main>
          <ErrorNote error={error} />
          <Outlet />
        </main>
      </div>
    </div>
  );
}
function PaymentOverview() {
  const state = useLoad(
    () =>
      request<Payment["PaymentHistoryPage"]>("payments", "/api/payments", {
        query: { page: 0, size: 5 },
      }),
    [],
  );
  return (
    <Panel
      title="Recent payments"
      aside={<Link to="/payments">View all →</Link>}
    >
      <Load state={state}>
        {(d) => (
          <>
            <p className="muted">{d.totalElements} total payment records</p>
            <Table
              headers={["Reference", "Amount", "Status"]}
              rows={d.content.map((p) => [
                <Link to={"/payments/" + p.paymentId}>
                  {p.merchantReference}
                </Link>,
                money(p.amount, p.currency),
                <Badge value={p.status} />,
              ])}
            />
          </>
        )}
      </Load>
    </Panel>
  );
}
function InvoiceOverview() {
  const state = useLoad(
    () =>
      request<Invoice["PageResponseInvoice"]>("invoices", "/api/invoices", {
        query: { page: 0, size: 5 },
      }),
    [],
  );
  return (
    <Panel
      title="Recent invoices"
      aside={<Link to="/invoices">View all →</Link>}
    >
      <Load state={state}>
        {(d) => (
          <>
            <p className="muted">{d.totalElements} total invoice records</p>
            <Table
              headers={["Customer", "Total", "Status"]}
              rows={d.content.map((i) => [
                <Link to={"/invoices/" + i.id}>{i.customerName}</Link>,
                money(i.total, i.currency),
                <Badge value={i.status} />,
              ])}
            />
          </>
        )}
      </Load>
    </Panel>
  );
}
function BalanceCard({ account }: { account: Ledger["AccountResponse"] }) {
  const state = useLoad(
    () =>
      request<Ledger["BalanceResponse"]>(
        "ledger",
        "/api/v1/ledger/accounts/" + account.id + "/balance",
      ),
    [account.id],
  );
  return (
    <div className="balance-card">
      <span>{account.accountName}</span>
      <Load state={state}>
        {(b) => (
          <div className="big-amount">{money(b.balance, b.currency)}</div>
        )}
      </Load>
      <Link to={"/ledger/accounts/" + account.id}>View statement →</Link>
    </div>
  );
}
function WalletOverview() {
  const state = useLoad(
    () =>
      request<Ledger["AccountPageResponse"]>(
        "ledger",
        "/api/v1/ledger/accounts",
        { query: { page: 0, size: 4 } },
      ),
    [],
  );
  return (
    <Panel
      title="Ledger accounts"
      aside={<Link to="/ledger">All accounts →</Link>}
    >
      <Load state={state}>
        {(d) =>
          d.content.length ? (
            <div className="stats">
              {d.content.map((a) => (
                <BalanceCard key={a.id} account={a} />
              ))}
            </div>
          ) : (
            <p>
              No accounts yet. Ask a platform administrator to create one if
              needed.
            </p>
          )
        }
      </Load>
    </Panel>
  );
}
function Dashboard() {
  const { user, can } = useAuth();
  return (
    <>
      <Heading
        title="Overview"
        description="Your PayLite workspace."
        action={
          can("INVOICE_CREATE") && (
            <Link className="primary" to="/invoices/new">
              + Create invoice
            </Link>
          )
        }
      />
      <div className="welcome">
        <div>
          <span>PAYLITE</span>
          <h2>
            {user?.role === "PLATFORM_ADMIN"
              ? "Platform operations"
              : "Merchant workspace"}
          </h2>
          <p>Manage simulated payments and review their accounting records.</p>
        </div>
        <div className="welcome-mark" aria-hidden="true">
          ₹
        </div>
      </div>
      {can("LEDGER_READ") && <WalletOverview />}
      <div className="two-col">
        {can("PAYMENT_READ") && <PaymentOverview />}
        {can("INVOICE_READ") && <InvoiceOverview />}
      </div>
      {user?.role === "PLATFORM_ADMIN" && (
        <div className="two-col">
          <Panel title="Merchant lifecycle">
            <p>Approve or manage merchant registrations.</p>
            <Link to="/admin/merchants">Manage merchants →</Link>
          </Panel>
          <Panel title="Accounting controls">
            <p>Reconcile journal totals by currency.</p>
            <Link to="/admin/trial-balance">View trial balance →</Link>
          </Panel>
        </div>
      )}
    </>
  );
}
export default function App() {
  return (
    <BrowserRouter>
      <AuthProvider>
        <Routes>
          <Route path="/login" element={<Login />} />
          <Route path="/register" element={<Register />} />
          <Route path="/pay/:token" element={<Checkout />} />
          <Route
            path="/api/public/payment-links/:token"
            element={<Checkout />}
          />
          <Route element={<Guard />}>
            <Route element={<Layout />}>
              <Route path="/dashboard" element={<Dashboard />} />
              <Route element={<Guard permission="PAYMENT_READ" />}>
                <Route path="/payments" element={<Payments />} />
                <Route
                  path="/payments/:paymentId"
                  element={<PaymentDetail />}
                />
              </Route>
              <Route element={<Guard permission="PAYMENT_CREATE" />}>
                <Route path="/payments/new" element={<NewPayment />} />
              </Route>
              <Route element={<Guard permission="INVOICE_READ" />}>
                <Route path="/invoices" element={<Invoices />} />
                <Route
                  path="/invoices/:invoiceId"
                  element={<InvoiceDetail />}
                />
              </Route>
              <Route element={<Guard permission="INVOICE_CREATE" />}>
                <Route path="/invoices/new" element={<NewInvoice />} />
              </Route>
              <Route element={<Guard permission="INVOICE_UPDATE" />}>
                <Route
                  path="/invoices/:invoiceId/edit"
                  element={<EditInvoice />}
                />
              </Route>
              <Route element={<Guard permission="LEDGER_READ" />}>
                <Route path="/ledger" element={<Accounts />} />
                <Route
                  path="/ledger/accounts/:accountId"
                  element={<Account />}
                />
                <Route path="/ledger/summary" element={<Summary />} />
              </Route>
              <Route element={<Guard role="PLATFORM_ADMIN" />}>
                <Route path="/ledger/manage" element={<LedgerManage />} />
              </Route>
              <Route
                element={
                  <Guard
                    permission="TRIAL_BALANCE_READ"
                    role="PLATFORM_ADMIN"
                  />
                }
              >
                <Route path="/admin/trial-balance" element={<Trial />} />
              </Route>
              <Route
                element={
                  <Guard permission="MERCHANT_APPROVE" role="PLATFORM_ADMIN" />
                }
              >
                <Route path="/admin/merchants" element={<MerchantAdmin />} />
              </Route>
              <Route
                element={
                  <Guard permission="USER_MANAGE" role="MERCHANT_ADMIN" />
                }
              >
                <Route path="/team" element={<Team />} />
              </Route>
              <Route element={<Guard permission="ASSISTANT_USE" />}>
                <Route path="/assistant" element={<Chat />} />
              </Route>
            </Route>
          </Route>
          <Route path="/" element={<Navigate to="/dashboard" replace />} />
          <Route
            path="*"
            element={
              <div className="center-page">
                <h1>Page not found</h1>
                <Link to="/">Return to PayLite</Link>
              </div>
            }
          />
        </Routes>
      </AuthProvider>
    </BrowserRouter>
  );
}
