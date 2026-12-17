import type { components as M } from "./types/merchant";
import type { components as P } from "./types/payments";
import type { components as L } from "./types/ledger";
import type { components as I } from "./types/invoices";
import type { components as A } from "./types/assistant";
export type Merchant = M["schemas"];
export type Payment = P["schemas"];
export type Ledger = L["schemas"];
export type Invoice = I["schemas"];
export type Assistant = A["schemas"];
type Service = "merchant" | "payments" | "ledger" | "invoices" | "assistant";
type Options = {
  method?: "GET" | "POST" | "PUT" | "PATCH";
  body?: unknown;
  query?: Record<string, string | number | undefined>;
  key?: string;
  public?: boolean;
  pdf?: boolean;
};
export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
  ) {
    super(message);
  }
}
let session: Merchant["TokenPair"] | null = null;
let expiry = 0;
let refreshPending: Promise<void> | null = null;
let sessionGeneration = 0;
let onExpired = () => {};
export function watchExpiry(fn: () => void) {
  onExpired = fn;
}
export function setSession(tokens: Merchant["TokenPair"] | null) {
  sessionGeneration++;
  session = tokens;
  expiry = tokens ? Date.now() + tokens.expiresIn * 1000 : 0;
}
export function newKey() {
  return crypto.randomUUID();
}
async function raw<T>(
  service: Service,
  path: string,
  opts: Options = {},
  token?: string,
): Promise<T> {
  const q = new URLSearchParams();
  Object.entries(opts.query || {}).forEach(([k, v]) => {
    if (v !== undefined && v !== "") q.set(k, String(v));
  });
  const headers: Record<string, string> = {
    Accept: opts.pdf ? "application/pdf, application/json" : "application/json",
    "X-Correlation-Id": newKey(),
  };
  if (opts.body !== undefined) headers["Content-Type"] = "application/json";
  if (token) headers.Authorization = "Bearer " + token;
  if (opts.key) headers["Idempotency-Key"] = opts.key;
  const controller = new AbortController();
  const timer = setTimeout(
    () => controller.abort(),
    service === "assistant" ? 150000 : 25000,
  );
  try {
    const res = await fetch(
      "/gateway/" + service + path + (q.size ? "?" + q : ""),
      {
        method: opts.method || "GET",
        headers,
        body: opts.body === undefined ? undefined : JSON.stringify(opts.body),
        signal: controller.signal,
        cache: "no-store",
        credentials: "omit",
        redirect: "error",
      },
    );
    if (res.ok && opts.pdf) {
      if (res.headers.get("content-type")?.split(";")[0] !== "application/pdf")
        throw new ApiError(
          res.status,
          "The invoice service did not return a PDF.",
        );
      return (await res.blob()) as T;
    }
    const data = await res.json().catch(() => null);
    if (!res.ok) {
      const code = typeof data?.code === "string" ? data.code : "";
      const correlation =
        typeof data?.correlationId === "string"
          ? data.correlationId
          : headers["X-Correlation-Id"];
      throw new ApiError(
        res.status,
        [
          `HTTP ${res.status}`,
          code,
          typeof data?.detail === "string"
            ? data.detail
            : "Request unsuccessful",
          `Reference: ${correlation}`,
        ]
          .filter(Boolean)
          .join(" · "),
      );
    }
    return data as T;
  } catch (e) {
    if (e instanceof ApiError) throw e;
    throw new ApiError(
      0,
      "Service unavailable or request timed out. Check your backend; for a write, verify its result before retrying.",
    );
  } finally {
    clearTimeout(timer);
  }
}
async function refresh() {
  if (!session) throw new ApiError(401, "Sign in required");
  if (!refreshPending) {
    const generation = sessionGeneration;
    const refreshToken = session.refreshToken;
    refreshPending = raw<Merchant["TokenPair"]>(
      "merchant",
      "/api/v1/auth/refresh",
      { method: "POST", body: { refreshToken } },
    )
      .then((tokens) => {
        if (generation === sessionGeneration) {
          session = tokens;
          expiry = Date.now() + tokens.expiresIn * 1000;
        }
      })
      .catch((e) => {
        if (generation === sessionGeneration) {
          setSession(null);
          onExpired();
        }
        throw e;
      })
      .finally(() => {
        refreshPending = null;
      });
  }
  return refreshPending;
}
export async function request<T>(
  service: Service,
  path: string,
  opts: Options = {},
): Promise<T> {
  if (opts.public) return raw<T>(service, path, opts);
  if (!session) throw new ApiError(401, "Sign in required");
  if (Date.now() > expiry - 30000) await refresh();
  const generation = sessionGeneration;
  try {
    return await raw<T>(service, path, opts, session?.accessToken);
  } catch (e) {
    if (
      e instanceof ApiError &&
      e.status === 401 &&
      generation === sessionGeneration
    ) {
      setSession(null);
      onExpired();
    }
    throw e;
  }
}
export async function signIn(body: Merchant["LoginRequest"]) {
  const tokens = await request<Merchant["TokenPair"]>(
    "merchant",
    "/api/v1/auth/login",
    { method: "POST", body, public: true },
  );
  return tokens;
}
export async function signOut() {
  if (refreshPending) await refreshPending.catch(() => {});
  const token = session?.refreshToken;
  setSession(null);
  if (token)
    await raw("merchant", "/api/v1/auth/logout", {
      method: "POST",
      body: { refreshToken: token },
    });
}
export const id = (v: string) => encodeURIComponent(v);
export type Claims = {
  userId: string;
  merchantId: string | null;
  role: string;
  permissions: string[];
  exp: number;
};
export function claimsOf(token: string): Claims {
  const base = token.split(".")[1].replace(/-/g, "+").replace(/_/g, "/");
  const decoded = JSON.parse(
    new TextDecoder().decode(
      Uint8Array.from(atob(base), (c) => c.charCodeAt(0)),
    ),
  ) as Claims;
  if (
    !["MERCHANT_ADMIN", "MERCHANT_STAFF", "PLATFORM_ADMIN"].includes(
      decoded.role,
    ) ||
    !Array.isArray(decoded.permissions) ||
    !decoded.userId
  )
    throw new Error("Unexpected JWT claims");
  return decoded;
}
