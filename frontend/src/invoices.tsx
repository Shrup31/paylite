import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { request, id, type Invoice } from "./api";
import {
  useAuth,
  Panel,
  Heading,
  Field,
  Form,
  val,
  Load,
  useLoad,
  Table,
  Pager,
  Badge,
  money,
  Facts,
  today,
  ErrorNote,
} from "./common";
import { TestFields } from "./payments";
const base = "/api/invoices";
export function Invoices() {
  const { can } = useAuth();
  const [page, setPage] = useState(0),
    [filters, setFilters] = useState<Record<string, string>>({});
  const state = useLoad(
    () =>
      request<Invoice["PageResponseInvoice"]>("invoices", base, {
        query: { page, size: 10, ...filters },
      }),
    [page, filters],
  );
  return (
    <>
      <Heading
        title="Invoices"
        description="Create invoices, send payment links and track collection."
        action={
          can("INVOICE_CREATE") && (
            <Link className="primary" to="/invoices/new">
              + New invoice
            </Link>
          )
        }
      />
      <Panel title="Invoice history">
        <Form
          className="inline-form"
          label="Apply filters"
          onSubmit={async (f) => {
            setPage(0);
            setFilters({
              status: val(f, "status"),
              customer: val(f, "customer"),
              dueFrom: val(f, "from"),
              dueTo: val(f, "to"),
            });
          }}
        >
          <Field
            name="status"
            label="Status (blank = all)"
            options={["", "DRAFT", "SENT", "PAID", "OVERDUE", "CANCELLED"]}
            required={false}
          />
          <Field name="customer" label="Customer" required={false} />
          <Field name="from" label="Due from" type="date" required={false} />
          <Field name="to" label="Due to" type="date" required={false} />
        </Form>
        <Load state={state}>
          {(d) => (
            <>
              <Table
                headers={[
                  "Invoice",
                  "Customer",
                  "Total",
                  "Due date",
                  "Status",
                  "",
                ]}
                rows={d.content.map((i) => [
                  i.invoiceNumber,
                  i.customerName,
                  money(i.total, i.currency),
                  i.dueDate,
                  <Badge value={i.status} />,
                  <Link to={"/invoices/" + i.id}>View →</Link>,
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
const blank = () => ({ itemName: "", quantity: 1, unitPrice: 0 });
function InvoiceEditor({
  existing,
}: {
  existing?: Invoice["InvoiceResponse"];
}) {
  const nav = useNavigate();
  const [items, setItems] = useState<Invoice["LineItemRequest"][]>(
    existing?.items.map(({ itemName, quantity, unitPrice }) => ({
      itemName,
      quantity,
      unitPrice,
    })) || [blank()],
  );
  function change(i: number, k: string, v: string) {
    setItems((old) =>
      old.map((item, j) =>
        i === j ? { ...item, [k]: k === "itemName" ? v : Number(v) } : item,
      ),
    );
  }
  return (
    <Panel title={existing ? "Edit draft" : "Invoice details"}>
      <Form
        label={existing ? "Save changes" : "Create draft"}
        onSubmit={async (f) => {
          const body: Invoice["InvoiceRequest"] = {
            customerName: val(f, "customerName"),
            customerEmail: val(f, "customerEmail"),
            currency: val(f, "currency") as "INR" | "USD",
            dueDate: val(f, "dueDate"),
            items,
          };
          const d = await request<Invoice["InvoiceResponse"]>(
            "invoices",
            base + (existing ? "/" + id(existing.id) : ""),
            { method: existing ? "PUT" : "POST", body },
          );
          nav("/invoices/" + d.id);
        }}
      >
        <div className="form-grid">
          <Field
            name="customerName"
            label="Customer name"
            value={existing?.customerName}
          />
          <Field
            name="customerEmail"
            label="Customer email"
            type="email"
            value={existing?.customerEmail}
          />
          <Field
            name="currency"
            label="Currency"
            options={["INR", "USD"]}
            value={existing?.currency}
          />
          <Field
            name="dueDate"
            label="Due date"
            type="date"
            value={existing?.dueDate || today()}
          />
        </div>
        <h3>Line items</h3>
        {items.map((item, i) => (
          <div className="line-item" key={i}>
            <label className="field">
              <span>Item name</span>
              <input
                required
                value={item.itemName}
                onChange={(e) => change(i, "itemName", e.target.value)}
              />
            </label>
            <label className="field">
              <span>Quantity</span>
              <input
                type="number"
                required
                min="1"
                step="1"
                value={item.quantity}
                onChange={(e) => change(i, "quantity", e.target.value)}
              />
            </label>
            <label className="field">
              <span>Unit price</span>
              <input
                type="number"
                required
                min=".01"
                step=".01"
                value={item.unitPrice}
                onChange={(e) => change(i, "unitPrice", e.target.value)}
              />
            </label>
            <button
              type="button"
              disabled={items.length === 1}
              onClick={() => setItems((a) => a.filter((_, j) => j !== i))}
            >
              Remove
            </button>
          </div>
        ))}
        <button type="button" onClick={() => setItems((a) => [...a, blank()])}>
          + Add item
        </button>
        <p className="muted">
          Estimated subtotal:{" "}
          {items.reduce((s, i) => s + i.quantity * i.unitPrice, 0).toFixed(2)}{" "}
          (before tax). Final totals come from the server.
        </p>
      </Form>
    </Panel>
  );
}
export function NewInvoice() {
  return (
    <>
      <Heading
        title="Create invoice"
        action={<Link to="/invoices">← Invoices</Link>}
      />
      <InvoiceEditor />
    </>
  );
}
export function EditInvoice() {
  const { invoiceId = "" } = useParams();
  const state = useLoad(
    () =>
      request<Invoice["InvoiceResponse"]>(
        "invoices",
        base + "/" + id(invoiceId),
      ),
    [invoiceId],
  );
  return (
    <>
      <Heading title="Edit invoice" />
      <Load state={state}>
        {(i) =>
          i.status === "DRAFT" ? (
            <InvoiceEditor existing={i} />
          ) : (
            <Panel>Only draft invoices can be edited.</Panel>
          )
        }
      </Load>
    </>
  );
}
function checkoutLink(url: string) {
  const u = new URL(url, window.location.origin);
  const match = u.pathname.match(
    /\/(?:api\/public\/payment-links|pay)\/([^/]+)$/,
  );
  if (!match)
    throw new Error(
      "The invoice service returned an unsupported payment link format.",
    );
  return window.location.origin + "/pay/" + match[1];
}
export function InvoiceDetail() {
  const { invoiceId = "" } = useParams();
  const { can } = useAuth();
  const state = useLoad(
    () =>
      request<Invoice["InvoiceResponse"]>(
        "invoices",
        base + "/" + id(invoiceId),
      ),
    [invoiceId],
  );
  const [link, setLink] = useState<{ invoiceId: string; url: string } | null>(
      null,
    ),
    [copyError, setCopyError] = useState<unknown>(null),
    [copied, setCopied] = useState(false);
  return (
    <>
      <Heading
        title="Invoice details"
        action={<Link to="/invoices">← Invoices</Link>}
      />
      <Load state={state}>
        {(i) => (
          <>
            <Panel title={i.customerName} aside={<Badge value={i.status} />}>
              <Facts
                values={[
                  ["Invoice number", i.invoiceNumber],
                  ["Invoice ID", i.id],
                  ["Email", i.customerEmail],
                  ["Due", i.dueDate],
                  ["Subtotal", money(i.subtotal, i.currency)],
                  ["Tax", money(i.taxAmount, i.currency)],
                  ["Total", money(i.total, i.currency)],
                  ["INR equivalent", money(i.totalInr)],
                  ["Payment ID", i.paymentId || "—"],
                  ["Failure code", i.paymentFailureCode || "—"],
                ]}
              />
              {i.exchangeRateWarning && (
                <p className="warning">Exchange rate unavailable or stale.</p>
              )}
              <Table
                headers={["Item", "Quantity", "Unit price", "Total"]}
                rows={i.items.map((l) => [
                  l.itemName,
                  l.quantity,
                  money(l.unitPrice, i.currency),
                  money(l.lineTotal, i.currency),
                ])}
              />
              <div className="actions">
                <Form
                  label="Download PDF"
                  onSubmit={async () => {
                    const pdf = await request<Blob>(
                      "invoices",
                      base + "/" + id(i.id) + "/pdf",
                      { pdf: true },
                    );
                    const url = URL.createObjectURL(pdf);
                    const download = document.createElement("a");
                    download.href = url;
                    download.download = (i.invoiceNumber || i.id) + ".pdf";
                    download.click();
                    setTimeout(() => URL.revokeObjectURL(url), 30000);
                  }}
                />
                {i.status === "DRAFT" && can("INVOICE_UPDATE") && (
                  <Link
                    className="secondary"
                    to={"/invoices/" + i.id + "/edit"}
                  >
                    Edit draft
                  </Link>
                )}
                {i.status === "DRAFT" && can("INVOICE_SEND") && (
                  <Form
                    label="Send & create link"
                    after={state.reload}
                    onSubmit={async () => {
                      const result = await request<
                        Invoice["SendInvoiceResponse"]
                      >("invoices", base + "/" + id(i.id) + "/send", {
                        method: "POST",
                      });
                      setLink({
                        invoiceId: i.id,
                        url: checkoutLink(result.paymentUrl),
                      });
                    }}
                  />
                )}
                {["DRAFT", "SENT", "OVERDUE"].includes(i.status) &&
                  can("INVOICE_CANCEL") && (
                    <Form
                      label="Cancel invoice"
                      confirm="Cancel this unpaid invoice?"
                      after={state.reload}
                      onSubmit={() =>
                        request("invoices", base + "/" + id(i.id) + "/cancel", {
                          method: "POST",
                        })
                      }
                    />
                  )}
              </div>
              {i.status === "SENT" && link?.invoiceId !== i.id && (
                <p className="muted">
                  Keep the payment link returned when sending. This API does not
                  expose a link-retrieval endpoint.
                </p>
              )}
            </Panel>
            {link?.invoiceId === i.id &&
              ["SENT", "OVERDUE"].includes(i.status) && (
                <Panel title="Customer payment link">
                  <input aria-label="Payment link" readOnly value={link.url} />
                  <div className="actions">
                    <button
                      onClick={async () => {
                        try {
                          await navigator.clipboard.writeText(link.url);
                          setCopied(true);
                        } catch (e) {
                          setCopyError(e);
                        }
                      }}
                    >
                      {copied ? "Copied" : "Copy link"}
                    </button>
                    <a
                      className="secondary"
                      href={link.url}
                      target="_blank"
                      rel="noreferrer"
                    >
                      Open checkout ↗
                    </a>
                  </div>
                  <ErrorNote error={copyError} />
                </Panel>
              )}
          </>
        )}
      </Load>
    </>
  );
}
export function Checkout() {
  const { token = "" } = useParams();
  const [method, setMethod] = useState("CARD"),
    [result, setResult] = useState<Invoice["PaymentResultResponse"] | null>(
      null,
    );
  const state = useLoad(
    () =>
      request<Invoice["PublicInvoiceResponse"]>(
        "invoices",
        "/api/public/payment-links/" + id(token),
        { public: true },
      ),
    [token],
  );
  return (
    <div className="center-page checkout">
      <div className="brand">
        Pay<span>Lite</span>
      </div>
      <Panel title="Secure test checkout">
        <span className="demo-label">SIMULATION ONLY • NO REAL MONEY</span>
        <Load state={state}>
          {(i) => (
            <>
              <p>Invoice for {i.customerName}</p>
              <div className="big-amount">{money(i.total, i.currency)}</div>
              <Badge value={i.status} />
              <Table
                headers={["Item", "Qty", "Total"]}
                rows={i.items.map((l) => [
                  l.itemName,
                  l.quantity,
                  money(l.lineTotal, i.currency),
                ])}
              />
              <Facts
                values={[
                  ["Subtotal", money(i.subtotal, i.currency)],
                  ["Tax", money(i.taxAmount, i.currency)],
                  ["Due", i.dueDate],
                ]}
              />
              {result && (
                <div
                  role="status"
                  className={result.status === "CAPTURED" ? "success" : "error"}
                >
                  {result.status === "CAPTURED"
                    ? "Payment captured successfully."
                    : "Payment failed: " + (result.code || "Unknown reason")}
                  {result.paymentId && <p>Payment ID: {result.paymentId}</p>}
                </div>
              )}
              {["SENT", "OVERDUE"].includes(i.status) &&
                result?.status !== "CAPTURED" && (
                  <>
                    <label className="field">
                      <span>Test payment method</span>
                      <select
                        value={method}
                        onChange={(e) => setMethod(e.target.value)}
                      >
                        <option>CARD</option>
                        <option>UPI</option>
                      </select>
                    </label>
                    <Form
                      key={method}
                      label={"Pay " + money(i.total, i.currency)}
                      confirm="Submit this simulated payment?"
                      onSubmit={async (f) => {
                        const body: Invoice["PayRequest"] =
                          method === "CARD"
                            ? {
                                method: "CARD",
                                cardNumber: val(f, "cardNumber"),
                                expiryMonth: "12",
                                expiryYear: String(
                                  new Date().getFullYear() + 2,
                                ),
                                cvv: "123",
                              }
                            : { method: "UPI", upiId: val(f, "upiId") };
                        const r = await request<
                          Invoice["PaymentResultResponse"]
                        >(
                          "invoices",
                          "/api/public/payment-links/" +
                            id(token) +
                            "/payments",
                          { method: "POST", public: true, body },
                        );
                        setResult(r);
                      }}
                    >
                      <TestFields method={method} />
                    </Form>
                  </>
                )}
            </>
          )}
        </Load>
        {result?.status === "CAPTURED" && (
          <button onClick={state.reload}>Refresh invoice status</button>
        )}
      </Panel>
    </div>
  );
}
