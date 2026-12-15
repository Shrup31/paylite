import { useState } from "react";
import { Link, useParams } from "react-router-dom";
import { request, id, type Ledger } from "./api";
import {
  useAuth,
  Panel,
  Heading,
  Field,
  Form,
  val,
  num,
  Load,
  useLoad,
  Table,
  Pager,
  Badge,
  money,
  date,
  Facts,
  today,
} from "./common";
const base = "/api/v1/ledger";
const currency = ["INR", "USD"] as const;
export function Accounts() {
  const { user } = useAuth();
  const [page, setPage] = useState(0);
  const state = useLoad(
    () =>
      request<Ledger["AccountPageResponse"]>("ledger", base + "/accounts", {
        query: { page, size: 10 },
      }),
    [page],
  );
  return (
    <>
      <Heading
        title="Wallet & ledger"
        description="Balances and append-only journal entries."
        action={
          user?.role === "PLATFORM_ADMIN" && (
            <Link className="primary" to="/ledger/manage">
              Manage ledger
            </Link>
          )
        }
      />
      <Panel title="Accounts">
        <Load state={state}>
          {(d) => (
            <>
              <Table
                headers={["Account", "Type", "Currency", "Status", ""]}
                rows={d.content.map((a) => [
                  a.accountName,
                  a.accountType,
                  a.currency,
                  <Badge value={a.status} />,
                  <Link to={"/ledger/accounts/" + a.id}>
                    Balance & statement →
                  </Link>,
                ])}
              />
              <Pager page={page} total={d.totalPages} onChange={setPage} />
            </>
          )}
        </Load>
      </Panel>
    </>
  );
}
export function Account() {
  const { accountId = "" } = useParams();
  const [page, setPage] = useState(0),
    [filter, setFilter] = useState({ from: "", to: "" });
  const account = useLoad(
    () =>
      request<Ledger["AccountResponse"]>(
        "ledger",
        base + "/accounts/" + id(accountId),
      ),
    [accountId],
  );
  const balance = useLoad(
    () =>
      request<Ledger["BalanceResponse"]>(
        "ledger",
        base + "/accounts/" + id(accountId) + "/balance",
      ),
    [accountId],
  );
  const entries = useLoad(
    () =>
      request<Ledger["StatementPageResponse"]>(
        "ledger",
        base + "/accounts/" + id(accountId) + "/statement",
        { query: { page, size: 15, ...filter } },
      ),
    [accountId, page, filter],
  );
  return (
    <>
      <Heading
        title="Account statement"
        action={<Link to="/ledger">← Accounts</Link>}
      />
      <div className="two-col">
        <Panel title="Account">
          <Load state={account}>
            {(a) => (
              <Facts
                values={[
                  ["Name", a.accountName],
                  ["Account ID", a.id],
                  ["Currency", a.currency],
                  ["Normal balance", a.normalBalance],
                ]}
              />
            )}
          </Load>
        </Panel>
        <Panel title="Current balance">
          <Load state={balance}>
            {(b) => (
              <>
                <div className="big-amount">{money(b.balance, b.currency)}</div>
                <p className="muted">As of {date(b.asOf)}</p>
                <button onClick={balance.reload}>Refresh balance</button>
              </>
            )}
          </Load>
        </Panel>
      </div>
      <Panel title="Journal entries">
        <Form
          label="Apply date range"
          className="inline-form"
          onSubmit={async (f) => {
            setPage(0);
            setFilter({ from: val(f, "from"), to: val(f, "to") });
          }}
        >
          <Field name="from" label="From (UTC)" type="date" required={false} />
          <Field name="to" label="To (UTC)" type="date" required={false} />
        </Form>
        <Load state={entries}>
          {(d) => (
            <>
              <Table
                headers={[
                  "Transaction",
                  "Reference",
                  "Type",
                  "Debit",
                  "Credit",
                  "Date",
                ]}
                rows={d.content.map((e) => [
                  <span className="mono">{e.transactionId}</span>,
                  e.referenceId,
                  e.transactionType,
                  e.entryType === "DEBIT" ? money(e.amount, e.currency) : "—",
                  e.entryType === "CREDIT" ? money(e.amount, e.currency) : "—",
                  date(e.createdAt),
                ])}
              />
              <Pager page={page} total={d.totalPages} onChange={setPage} />
            </>
          )}
        </Load>
      </Panel>
    </>
  );
}
export function Summary() {
  const { user } = useAuth();
  const [data, setData] = useState<Ledger["DailySummaryResponse"] | null>(null);
  return (
    <>
      <Heading
        title="Daily summary"
        description="Server-calculated totals for a merchant, currency and UTC date."
      />
      <Panel title="Report parameters">
        <Form
          label="Generate report"
          className="inline-form"
          onSubmit={async (f) =>
            setData(
              await request<Ledger["DailySummaryResponse"]>(
                "ledger",
                base + "/reports/daily-summary",
                {
                  query: {
                    merchantId:
                      user?.role === "PLATFORM_ADMIN"
                        ? val(f, "merchantId")
                        : user?.merchantId || "",
                    currency: val(f, "currency"),
                    date: val(f, "date"),
                  },
                },
              ),
            )
          }
        >
          {user?.role === "PLATFORM_ADMIN" && (
            <Field name="merchantId" label="Merchant UUID" />
          )}
          <Field name="currency" label="Currency" options={currency} />
          <Field name="date" label="UTC date" type="date" value={today()} />
        </Form>
      </Panel>
      {data && (
        <>
          <p className="muted">
            {data.date} · {data.currency} · {data.merchantId}
          </p>
          <div className="stats">
            {(
              [
                ["Captured", data.totalCaptured],
                ["Fees", data.totalFees],
                ["Refunds", data.totalRefunds],
                ["Payouts", data.totalPayouts],
                ["Net", data.net],
              ] as const
            ).map(([label, amount]) => (
              <Panel key={label}>
                <span className="muted">{label}</span>
                <div className="big-amount">{money(amount, data.currency)}</div>
              </Panel>
            ))}
          </div>
        </>
      )}
    </>
  );
}
export function Trial() {
  const state = useLoad(
    () =>
      request<Ledger["TrialBalanceLine"][]>(
        "ledger",
        base + "/reports/trial-balance",
      ),
    [],
  );
  return (
    <>
      <Heading
        title="Trial balance"
        description="Check whether total debits equal total credits for each currency."
        action={<button onClick={state.reload}>Refresh</button>}
      />
      <Panel>
        <Load state={state}>
          {(d) => (
            <Table
              headers={["Currency", "Total debits", "Total credits", "Status"]}
              rows={d.map((r) => [
                r.currency,
                money(r.totalDebits, r.currency),
                money(r.totalCredits, r.currency),
                <Badge value={r.balanced ? "Balanced" : "Unbalanced"} />,
              ])}
            />
          )}
        </Load>
      </Panel>
    </>
  );
}
export function LedgerManage() {
  const { can } = useAuth();
  const [result, setResult] = useState<Ledger["LedgerResponse"] | null>(null),
    [account, setAccount] = useState<Ledger["AccountResponse"] | null>(null);
  return (
    <>
      <Heading
        title="Ledger administration"
        description="Authorized platform operations. All money movements are recorded by the backend."
      />
      <div className="two-col">
        <Panel title="Create merchant account">
          <Form
            label="Create account"
            onSubmit={async (f) =>
              setAccount(
                await request<Ledger["AccountResponse"]>(
                  "ledger",
                  base + "/accounts",
                  {
                    method: "POST",
                    body: {
                      merchantId: val(f, "merchantId"),
                      currency: val(f, "currency") as Ledger["Currency"],
                    } satisfies Ledger["CreateAccountRequest"],
                  },
                ),
              )
            }
          >
            <Field name="merchantId" label="Merchant UUID" />
            <Field name="currency" label="Currency" options={currency} />
          </Form>
          {account && (
            <Link to={"/ledger/accounts/" + account.id}>
              View {account.accountName}
            </Link>
          )}
        </Panel>
        {can("PAYOUT_CREATE") && (
          <Panel title="Payout">
            <Form
              label="Post payout"
              confirm="Post this simulated payout?"
              onSubmit={async (f, key) =>
                setResult(
                  await request<Ledger["LedgerResponse"]>(
                    "ledger",
                    base + "/payouts",
                    {
                      method: "POST",
                      key,
                      body: {
                        merchantId: val(f, "merchantId"),
                        currency: val(f, "currency") as Ledger["Currency"],
                        amount: num(f, "amount"),
                        bank: val(f, "bank") as Ledger["BankName"],
                        description: val(f, "description") || undefined,
                      } satisfies Ledger["PayoutRequest"],
                    },
                  ),
                )
              }
            >
              <Field name="merchantId" label="Merchant UUID" />
              <Field name="currency" label="Currency" options={currency} />
              <Field
                name="amount"
                label="Amount"
                type="number"
                min=".01"
                step=".01"
              />
              <Field name="bank" label="Bank" options={["HDFC", "SBI"]} />
              <Field name="description" label="Description" required={false} />
            </Form>
          </Panel>
        )}
        {can("LEDGER_REVERSE") && (
          <Panel title="Reverse transaction">
            <Form
              label="Post reversal"
              confirm="Create an opposite-entry reversal? Existing entries will not be edited."
              onSubmit={async (f, key) =>
                setResult(
                  await request<Ledger["LedgerResponse"]>(
                    "ledger",
                    base +
                      "/transactions/" +
                      id(val(f, "transactionId")) +
                      "/reverse",
                    {
                      method: "POST",
                      key,
                      body: {
                        reason: val(f, "reason"),
                      } satisfies Ledger["ReverseRequest"],
                    },
                  ),
                )
              }
            >
              <Field name="transactionId" label="Transaction UUID" />
              <Field name="reason" label="Reason" />
            </Form>
          </Panel>
        )}
      </div>
      {result && (
        <Panel title="Posting receipt">
          <Facts
            values={[
              ["Transaction", result.transactionId],
              ["Type", result.type],
              ["Total debit", money(result.totalDebit, result.currency)],
              ["Total credit", money(result.totalCredit, result.currency)],
              ["Replay", String(result.idempotentReplay)],
            ]}
          />
          <Table
            headers={["Account", "Entry type", "Amount"]}
            rows={result.entries.map((e) => [
              e.accountName,
              e.entryType,
              money(e.amount, result.currency),
            ])}
          />
        </Panel>
      )}
    </>
  );
}
