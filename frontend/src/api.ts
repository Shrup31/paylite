import type {components as M} from "./types/merchant";
import type {components as P} from "./types/payments";
import type {components as L} from "./types/ledger";
import type {components as I} from "./types/invoices";
import type {components as A} from "./types/assistant";

export type Merchant = M["schemas"];
export type Payment = P["schemas"];
export type Ledger = L["schemas"];
export type Invoice = I["schemas"];
export type Assistant = A["schemas"];

type Service =
    | "merchant"
    | "payments"
    | "ledger"
    | "invoices"
    | "assistant";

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

type BrowserAccess = Merchant["BrowserAccess"];

// Session management

let session: BrowserAccess | null = null;
let expiry = 0;
let idleUntil = 0;
let absoluteUntil = 0;
let activityAt = 0;

let expiryTimer: ReturnType<typeof setTimeout> | undefined;
let sessionGeneration = 0;

let onExpired = () => {
};
let onRenewed: (jwt: string) => void = () => {
};

let pending: Promise<void> | null = null;

// Synchronize session events between browser tabs.

const tabs =
    typeof window !== "undefined" &&
    typeof BroadcastChannel !== "undefined"
        ? new BroadcastChannel("paylite-session")
        : null;

export function watchExpiry(
    fn: () => void,
    renewed: (jwt: string) => void = () => {
    },
) {
  onExpired = fn;
  onRenewed = renewed;
}

// Schedule logout according to idle and absolute deadlines.

function scheduleExpiry() {
  clearTimeout(expiryTimer);

  if (!session || typeof window === "undefined") return;

  const delay = Math.min(absoluteUntil, idleUntil) - Date.now();

  expiryTimer = setTimeout(
      () => {
        if (Date.now() >= Math.min(absoluteUntil, idleUntil)) {
          expire();
        } else {
          scheduleExpiry();
        }
      },
      Math.max(0, delay),
  );
}

// Store access token and session information in memory.

function accept(tokens: BrowserAccess) {
  const now = Date.now();

  session = tokens;
  expiry = now + tokens.expiresIn * 1000;
  idleUntil = now + tokens.idleRemainingMs;
  absoluteUntil = now + tokens.absoluteRemainingMs;
  activityAt = now;

  scheduleExpiry();
}

export function setSession(tokens: BrowserAccess | null) {
  sessionGeneration++;
  pending = null;

  session = tokens;

  if (tokens) {
    accept(tokens);
  } else {
    clearTimeout(expiryTimer);
  }
}

function expire() {
  setSession(null);
  onExpired();
}

// Share session events without sharing credentials.

if (tabs) {
  tabs.onmessage = ({data}) => {
    if (!session) return;

    if (
        data.type === "login" &&
        data.ref !== session.sessionRef
    ) {
      return expire();
    }

    if (data.ref !== session.sessionRef) return;

    if (data.type === "logout") {
      return expire();
    }

    if (
        data.type === "activity" &&
        Number.isFinite(data.until)
    ) {
      idleUntil = Math.min(
          absoluteUntil,
          Math.max(idleUntil, data.until),
      );

      scheduleExpiry();
    }
  };
}

export function newKey() {
  return crypto.randomUUID();
}

// Common HTTP request handler.

async function raw<T>(
    service: Service,
    path: string,
    opts: Options = {},
    token?: string,
    browser?: { ref?: string },
): Promise<T> {
  const q = new URLSearchParams();

  Object.entries(opts.query || {}).forEach(([k, v]) => {
    if (v !== undefined && v !== "") {
      q.set(k, String(v));
    }
  });

  const headers: Record<string, string> = {
    Accept: opts.pdf
        ? "application/pdf, application/json"
        : "application/json",

    "X-Correlation-Id": newKey(),
  };

  if (opts.body !== undefined) {
    headers["Content-Type"] = "application/json";
  }

  if (browser) {
    headers["X-PayLite-Browser"] = "1";

    if (browser.ref) {
      headers["X-PayLite-Session"] = browser.ref;
    }
  }

  if (token) {
    headers.Authorization = "Bearer " + token;
  }

  if (opts.key) {
    headers["Idempotency-Key"] = opts.key;
  }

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

          body:
              opts.body === undefined
                  ? undefined
                  : JSON.stringify(opts.body),

          signal: controller.signal,

          cache: "no-store",

          credentials: browser ? "same-origin" : "omit",

          redirect: "error",
        },
    );

    if (res.ok && opts.pdf) {
      if (
          res.headers.get("content-type")?.split(";")[0] !==
          "application/pdf"
      ) {
        throw new ApiError(
            res.status,
            "The invoice service did not return a PDF.",
        );
      }

      return (await res.blob()) as T;
    }

    const data = await res.json().catch(() => null);

    if (!res.ok) {
      const code =
          typeof data?.code === "string" ? data.code : "";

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

// Browser authentication endpoints.

const browserPath = "/api/v1/auth/browser/";

// Serialize cookie operations across supported browser tabs.

function browserCall<T>(
    action: "login" | "refresh" | "activity" | "logout",
    ref?: string,
    body?: unknown,
) {
  const send = () =>
      raw<T>(
          "merchant",
          browserPath + action,
          {method: "POST", body},
          undefined,
          {ref},
      );

  return globalThis.navigator?.locks
      ? navigator.locks.request(
          "paylite-browser-cookie",
          send,
      )
      : send();
}

// Restore the existing session after a page refresh.

export async function restoreSession() {
  const generation = sessionGeneration;

  try {
    const tokens =
        await browserCall<BrowserAccess>("refresh");

    if (sessionGeneration !== generation) {
      return null;
    }

    const user = claimsOf(tokens.accessToken);

    setSession(tokens);

    // Preserve the actual last activity time.
    activityAt =
        Date.now() -
        (tokens.idleTimeoutMs - tokens.idleRemainingMs);

    return user;
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) {
      return null;
    }

    throw e;
  }
}

// Prepare the session before a protected API request.

async function prepare(
    current: BrowserAccess,
    generation: number,
) {
  const now = Date.now();

  // Check idle and absolute timeout.

  if (now >= Math.min(idleUntil, absoluteUntil)) {
    throw new ApiError(
        401,
        "Session expired. Sign in again.",
    );
  }

  // Renew only when the access token is near expiry.

  const renew =
      expiry <= now + 30000 &&
      (expiry < absoluteUntil - 1000 || expiry <= now);

  if (renew) {
    const tokens = await browserCall<BrowserAccess>(
        "refresh",
        current.sessionRef,
    );

    if (generation !== sessionGeneration) return;

    if (tokens.sessionRef !== current.sessionRef) {
      throw new ApiError(401, "Session changed");
    }

    accept(tokens);

    onRenewed(tokens.accessToken);

  } else if (now - activityAt >= 2000) {

    // Update last activity without issuing new credentials.

    await browserCall<void>(
        "activity",
        current.sessionRef,
    );

    if (generation !== sessionGeneration) return;

    activityAt = now;

    idleUntil = Math.min(
        absoluteUntil,
        now + current.idleTimeoutMs,
    );

    scheduleExpiry();

  } else {
    return;
  }

  tabs?.postMessage({
    type: "activity",
    ref: current.sessionRef,
    until: idleUntil,
  });
}

// Common API request method used by all modules.

export async function request<T>(
    service: Service,
    path: string,
    opts: Options = {},
): Promise<T> {

  // Public endpoints do not require authentication.

  if (opts.public) {
    return raw<T>(service, path, opts);
  }

  if (!session) {
    throw new ApiError(401, "Sign in required");
  }

  const generation = sessionGeneration;

  try {
    // Share session preparation between simultaneous requests.

    if (!pending) {
      pending = prepare(session, generation).finally(() => {
        if (generation === sessionGeneration) {
          pending = null;
        }
      });
    }

    await pending;

    if (
        generation !== sessionGeneration ||
        !session
    ) {
      throw new ApiError(401, "Session changed");
    }

    return await raw<T>(
        service,
        path,
        opts,
        session.accessToken,
    );

  } catch (e) {
    if (
        e instanceof ApiError &&
        e.status === 401 &&
        generation === sessionGeneration
    ) {
      expire();
    }

    throw e;
  }
}

// Login

export async function signIn(
    body: Merchant["LoginRequest"],
) {
  const tokens = await browserCall<BrowserAccess>(
      "login",
      undefined,
      body,
  );

  tabs?.postMessage({
    type: "login",
    ref: tokens.sessionRef,
  });

  return tokens;
}

// Logout

export async function signOut() {
  const current = session;

  if (!current) return;

  try {
    await browserCall<void>(
        "logout",
        current.sessionRef,
    );
  } catch (e) {
    if (!(e instanceof ApiError && e.status === 401)) {
      throw e;
    }
  }

  if (session?.sessionRef === current.sessionRef) {
    expire();
  }

  tabs?.postMessage({
    type: "logout",
    ref: current.sessionRef,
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

// Decode JWT claims for frontend display and navigation.

export function claimsOf(token: string): Claims {
  const base = token
      .split(".")[1]
      .replace(/-/g, "+")
      .replace(/_/g, "/");

  const decoded = JSON.parse(
      new TextDecoder().decode(
          Uint8Array.from(atob(base), (c) =>
              c.charCodeAt(0),
          ),
      ),
  ) as Claims;

  if (
      ![
        "MERCHANT_ADMIN",
        "MERCHANT_STAFF",
        "PLATFORM_ADMIN",
      ].includes(decoded.role) ||
      !Array.isArray(decoded.permissions) ||
      !decoded.userId
  ) {
    throw new Error("Unexpected JWT claims");
  }

  return decoded;
}