import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { request, id, type Payment } from "./api";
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
} from "./common";
const statuses = [
  "",
  "CREATED",
  "AUTHORIZED",
  "CAPTURED",
  "FAILED",
  "CANCELLED",
  "PARTIALLY_REFUNDED",
  "REFUNDED",
];
export const testCards = [
  "4111111111111111",
  "4000000000009995",
  "4000000000000002",
  "4000000000000119",
];
const cardLabels = ["Success", "Insufficient funds", "Declined", "Timeout"];
export function TestFields({ method }: { method: string }) {
  return method === "CARD" ? (
    <>
      <label className="field">
        <span>Simulator card scenario</span>
        <select name="cardNumber">
          {testCards.map((n, i) => (
            <option key={n} value={n}>
              {cardLabels[i]} · •••• {n.slice(-4)}
            </option>
          ))}
        </select>
      </label>
      <p className="muted">
        Synthetic expiry and CVV are supplied automatically. Never enter real
        card data.
      </p>
    </>
  ) : (
    <label className="field">
      <span>Simulator UPI scenario</span>
      <select name="upiId">
        <option value="success@bank">Success</option>
        <option value="faliure@bank">Declined</option>
      </select>
    </label>
  );
}
export function paymentCredentials(f: FormData, method: string) {
  return method === "CARD"
    ? {
        card: {
          number: val(f, "cardNumber"),
          expiryMonth: 12,
          expiryYear: new Date().getFullYear() + 2,
          cvv: "123",
        },
      }
    : { upi: { upiId: val(f, "upiId") } };
}
export function Payments() {
  const { can } = useAuth();
  const [page, setPage] = useState(0),
    [filters, setFilters] = useState<Record<string, string>>({});
  const state = useLoad(
    () =>
      request<Payment["PaymentHistoryPage"]>("payments", "/api/payments", {
        query: { page, size: 10, ...filters },
      }),
    [page, filters],
  );
  return (
    <>
      <Heading
        title="Payments"
        description="Track simulated payments and refunds."
        action={
          can("PAYMENT_CREATE") && (
            <Link className="primary" to="/payments/new">
              + New payment
            </Link>
          )
        }
      />
      <Panel title="Payment history">
        <Form
          className="inline-form"
          label="Apply filters"
          onSubmit={async (f) => {
            setPage(0);
            setFilters({
              status: val(f, "status"),
              fromDate: val(f, "from") ? val(f, "from") + "T00:00:00Z" : "",
              toDate: val(f, "to") ? val(f, "to") + "T23:59:59Z" : "",
              minAmount: val(f, "min"),
              maxAmount: val(f, "max"),
            });
          }}
        >
          <Field
            name="status"
            label="Status (blank = all)"
            options={statuses}
            required={false}
          />
          <Field name="from" label="From (UTC)" type="date" required={false} />
          <Field name="to" label="To (UTC)" type="date" required={false} />
          <Field
            name="min"
            label="Minimum"
            type="number"
            min="0"
            step=".01"
            required={false}
          />
          <Field
            name="max"
            label="Maximum"
            type="number"
            min="0"
            step=".01"
            required={false}
          />
        </Form>
        <Load state={state}>
          {(d) => (
            <>
              <Table
                headers={[
                  "Reference",
                  "Amount",
                  "Method",
                  "Status",
                  "Date",
                  "",
                ]}
                rows={d.content.map((p) => [
                  p.merchantReference,
                  money(p.amount, p.currency),
                  p.method,
                  <Badge value={p.status} />,
                  date(p.createdAt),
                  <Link to={"/payments/" + p.paymentId}>View →</Link>,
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
export function NewPayment() {
  const nav = useNavigate();
  return (
    <>
      <Heading
        title="Create payment"
        description="Start a simulated payment, then confirm it."
      />
      <Panel>
        <Form
          label="Create payment"
          onSubmit={async (f, key) => {
            const d = await request<Payment["CreatePaymentResponse"]>(
              "payments",
              "/api/payments",
              {
                method: "POST",
                key,
                body: {
                  amount: num(f, "amount"),
                  currency: val(f, "currency"),
                  method: val(f, "method"),
                  merchantReference: val(f, "merchantReference"),
                } satisfies Payment["CreatePaymentRequest"],
              },
            );
            nav("/payments/" + d.paymentId);
          }}
        >
          <Field name="merchantReference" label="Merchant reference" />
          <Field
            name="amount"
            label="Amount"
            type="number"
            min=".01"
            step=".01"
          />
          <Field name="currency" label="Currency" options={["INR", "USD"]} />
          <Field
            name="method"
            label="Payment method"
            options={["CARD", "UPI"]}
          />
        </Form>
      </Panel>
    </>
  );
}
export function PaymentDetail() {
  const { paymentId = "" } = useParams();
  const { can } = useAuth();
  const state = useLoad(
    () =>
      request<Payment["PaymentHistoryResponse"]>(
        "payments",
        "/api/payments/" + id(paymentId),
      ),
    [paymentId],
  );
  const [refund, setRefund] = useState<Payment["RefundResponse"] | null>(null);
  return (
    <>
      <Heading
        title="Payment details"
        action={<Link to="/payments">← Payments</Link>}
      />
      <Load state={state}>
        {(p) => (
          <>
            <Panel
              title={p.merchantReference}
              aside={<Badge value={p.status} />}
            >
              <Facts
                values={[
                  ["Payment ID", p.paymentId],
                  ["Amount", money(p.amount, p.currency)],
                  ["Method", p.method],
                  ["Platform fee", money(p.fee, p.currency)],
                  ["Created", date(p.createdAt)],
                  ["Failure reason", p.failureReason || "—"],
                  [
                    "Masked card",
                    p.cardLastFour ? "•••• " + p.cardLastFour : "—",
                  ],
                ]}
              />
            </Panel>
            <div className="two-col">
              {["CREATED", "AUTHORIZED"].includes(p.status) &&
                can("PAYMENT_CREATE") && (
                  <Panel title="Confirm test payment">
                    <Form
                      label="Confirm payment"
                      confirm="Submit this simulated payment?"
                      after={state.reload}
                      onSubmit={(f, key) =>
                        request(
                          "payments",
                          "/api/payments/" + id(paymentId) + "/confirm",
                          {
                            method: "POST",
                            key,
                            body: paymentCredentials(
                              f,
                              p.method,
                            ) satisfies Payment["ConfirmPaymentRequest"],
                          },
                        )
                      }
                    >
                      <TestFields method={p.method} />
                    </Form>
                  </Panel>
                )}
              {p.status === "CREATED" && can("PAYMENT_CANCEL") && (
                <Panel title="Cancel payment">
                  <Form
                    label="Cancel"
                    confirm="Cancel this payment?"
                    after={state.reload}
                    onSubmit={() =>
                      request(
                        "payments",
                        "/api/payments/" + id(paymentId) + "/cancel",
                        { method: "POST" },
                      )
                    }
                  />
                </Panel>
              )}
              {["CAPTURED", "PARTIALLY_REFUNDED"].includes(p.status) &&
                can("REFUND_CREATE") && (
                  <Panel title="Refund">
                    <Form
                      label="Request refund"
                      confirm="Confirm this simulated refund?"
                      after={state.reload}
                      onSubmit={async (f, key) =>
                        setRefund(
                          await request<Payment["RefundResponse"]>(
                            "payments",
                            "/api/payments/" + id(paymentId) + "/refund",
                            {
                              method: "POST",
                              key,
                              body: {
                                amount: num(f, "amount"),
                              } satisfies Payment["RefundRequest"],
                            },
                          ),
                        )
                      }
                    >
                      <Field
                        name="amount"
                        label="Refund amount"
                        type="number"
                        min=".01"
                        max={p.amount}
                        step=".01"
                      />
                    </Form>
                    <p className="muted">
                      The server validates the remaining refundable amount.
                    </p>
                  </Panel>
                )}
            </div>
            {refund && (
              <Panel title="Refund receipt">
                <Facts
                  values={[
                    ["Refund ID", refund.refundId],
                    ["Refunded", money(refund.amount, refund.currency)],
                    [
                      "Remaining",
                      money(refund.remainingRefundableAmount, refund.currency),
                    ],
                    ["Status", refund.paymentStatus],
                  ]}
                />
              </Panel>
            )}
          </>
        )}
      </Load>
    </>
  );
}
