import {
  useState,
  useEffect,
  useRef,
  createContext,
  useContext,
  type FormEvent,
  type ReactNode,
} from "react";
import { Link, Navigate, Outlet } from "react-router-dom";
import {
  claimsOf,
  setSession,
  signIn,
  signOut,
  watchExpiry,
  newKey,
  type Claims,
  type Merchant,
} from "./api";
type Auth = {
  user: Claims | null;
  enter: (body: Merchant["LoginRequest"]) => Promise<void>;
  leave: () => Promise<void>;
  can: (permission: string) => boolean;
};
const Context = createContext<Auth | null>(null);
export const useAuth = () => useContext(Context)!;
export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<Claims | null>(null);
  useEffect(() => {
    watchExpiry(() => setUser(null));
    return () => watchExpiry(() => {});
  }, []);
  const enter = async (body: Merchant["LoginRequest"]) => {
    const tokens = await signIn(body);
    const c = claimsOf(tokens.accessToken);
    setSession(tokens);
    setUser(c);
  };
  const leave = async () => {
    try {
      await signOut();
    } finally {
      setUser(null);
    }
  };
  return (
    <Context.Provider
      value={{
        user,
        enter,
        leave,
        can: (p) => !!user?.permissions.includes(p),
      }}
    >
      {children}
    </Context.Provider>
  );
}
export function Guard({
  permission,
  role,
}: {
  permission?: string;
  role?: string;
}) {
  const { user, can } = useAuth();
  if (!user) return <Navigate to="/login" replace />;
  if ((permission && !can(permission)) || (role && user.role !== role))
    return (
      <Panel>
        <h2>Access restricted</h2>
        <p>Your account does not have permission to view this page.</p>
        <Link to="/dashboard">Return to overview</Link>
      </Panel>
    );
  return <Outlet />;
}
export function Panel({
  children,
  title,
  aside,
}: {
  children: ReactNode;
  title?: string;
  aside?: ReactNode;
}) {
  return (
    <section className="panel">
      {title && (
        <div className="panel-title">
          <h2>{title}</h2>
          {aside}
        </div>
      )}
      {children}
    </section>
  );
}
export function Heading({
  title,
  description,
  action,
}: {
  title: string;
  description?: string;
  action?: ReactNode;
}) {
  return (
    <header className="heading">
      <div>
        <h1>{title}</h1>
        {description && <p>{description}</p>}
      </div>
      {action}
    </header>
  );
}
export function ErrorNote({ error }: { error: unknown }) {
  return error ? (
    <div role="alert" className="error">
      {error instanceof Error ? error.message : String(error)}
    </div>
  ) : null;
}
export function Badge({ value }: { value: string }) {
  let tone = [
    "CAPTURED",
    "PAID",
    "ACTIVE",
    "SUCCESS",
    "Enabled",
    "Balanced",
  ].includes(value)
    ? "good"
    : [
          "FAILED",
          "REJECTED",
          "CANCELLED",
          "SUSPENDED",
          "Disabled",
          "Unbalanced",
        ].includes(value)
      ? "bad"
      : "neutral";
  return <span className={"badge " + tone}>{value.replaceAll("_", " ")}</span>;
}
export function money(v: number | null | undefined, c = "INR") {
  return v == null
    ? "—"
    : new Intl.NumberFormat("en-IN", { style: "currency", currency: c }).format(
        v,
      );
}
export function date(v: string) {
  return v ? new Date(v).toLocaleString() : "—";
}
export const today = () => new Date().toISOString().slice(0, 10);
export function Field({
  label,
  name,
  type = "text",
  value,
  required = true,
  options,
  min,
  max,
  step,
  placeholder,
}: {
  label: string;
  name: string;
  type?: string;
  value?: string | number;
  required?: boolean;
  options?: readonly string[];
  min?: string | number;
  max?: string | number;
  step?: string;
  placeholder?: string;
}) {
  return (
    <label className="field">
      <span>{label}</span>
      {options ? (
        <select name={name} defaultValue={value} required={required}>
          {options.map((v) => (
            <option key={v}>{v}</option>
          ))}
        </select>
      ) : (
        <input
          name={name}
          type={type}
          defaultValue={value}
          required={required}
          min={min}
          max={max}
          step={step}
          placeholder={placeholder}
          autoComplete={type === "password" ? "new-password" : undefined}
        />
      )}
    </label>
  );
}
export const val = (f: FormData, k: string) => String(f.get(k) || "");
export const num = (f: FormData, k: string) => Number(val(f, k));
export function Form({
  children,
  onSubmit,
  label = "Save",
  className = "",
  confirm,
  after,
}: {
  children?: ReactNode;
  onSubmit: (f: FormData, key: string) => Promise<unknown>;
  label?: string;
  className?: string;
  confirm?: string;
  after?: () => void;
}) {
  const [busy, setBusy] = useState(false),
    [err, setErr] = useState<unknown>(null),
    [done, setDone] = useState(false);
  const key = useRef(newKey());
  const lock = useRef(false);
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (lock.current) return;
    if (confirm && !window.confirm(confirm)) return;
    const f = new FormData(e.currentTarget);
    lock.current = true;
    setBusy(true);
    setErr(null);
    setDone(false);
    try {
      await onSubmit(f, key.current);
      key.current = newKey();
      setDone(true);
      after?.();
    } catch (e) {
      setErr(e);
    } finally {
      lock.current = false;
      setBusy(false);
    }
  }
  return (
    <form
      className={"form " + className}
      onSubmit={submit}
      onChange={() => {
        key.current = newKey();
        setDone(false);
        setErr(null);
      }}
    >
      <fieldset disabled={busy} className="fields">
        {children}
        <button type="submit" className="primary">
          {busy ? "Working…" : label}
        </button>
      </fieldset>
      <ErrorNote error={err} />
      {done && (
        <p className="success" role="status">
          Request completed.
        </p>
      )}
    </form>
  );
}
export function useLoad<T>(fn: () => Promise<T>, deps: unknown[]) {
  const [data, setData] = useState<T | null>(null),
    [error, setError] = useState<unknown>(null),
    [loading, setLoading] = useState(true),
    [revision, setRevision] = useState(0);
  useEffect(() => {
    let live = true;
    setLoading(true);
    setData(null);
    setError(null);
    fn()
      .then((v) => {
        if (live) setData(v);
      })
      .catch((e) => {
        if (live) setError(e);
      })
      .finally(() => {
        if (live) setLoading(false);
      });
    return () => {
      live = false;
    };
  }, [...deps, revision]);
  return { data, error, loading, reload: () => setRevision((v) => v + 1) };
}
export function Load<T>({
  state,
  children,
}: {
  state: ReturnType<typeof useLoad<T>>;
  children: (data: T) => ReactNode;
}) {
  return state.loading ? (
    <p className="muted" role="status">
      Loading…
    </p>
  ) : state.error ? (
    <>
      <ErrorNote error={state.error} />
      <button onClick={state.reload}>Try again</button>
    </>
  ) : state.data != null ? (
    <>{children(state.data)}</>
  ) : (
    <p>No response.</p>
  );
}
export function Table({
  headers,
  rows,
}: {
  headers: string[];
  rows: ReactNode[][];
}) {
  return (
    <div className="table-scroll">
      <table>
        <thead>
          <tr>
            {headers.map((h) => (
              <th key={h}>{h}</th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.length ? (
            rows.map((r, i) => (
              <tr key={i}>
                {r.map((c, j) => (
                  <td key={j}>{c}</td>
                ))}
              </tr>
            ))
          ) : (
            <tr>
              <td colSpan={headers.length} className="muted">
                No records found.
              </td>
            </tr>
          )}
        </tbody>
      </table>
    </div>
  );
}
export function Pager({
  page,
  total,
  onChange,
}: {
  page: number;
  total: number;
  onChange: (n: number) => void;
}) {
  return (
    <div className="pager">
      <span>
        Page {page + 1} of {Math.max(total, 1)}
      </span>
      <button disabled={page === 0} onClick={() => onChange(page - 1)}>
        Previous
      </button>
      <button disabled={page + 1 >= total} onClick={() => onChange(page + 1)}>
        Next
      </button>
    </div>
  );
}
export function Facts({ values }: { values: [string, ReactNode][] }) {
  return (
    <dl className="facts">
      {values.map(([k, v]) => (
        <div key={k}>
          <dt>{k}</dt>
          <dd>{v}</dd>
        </div>
      ))}
    </dl>
  );
}
