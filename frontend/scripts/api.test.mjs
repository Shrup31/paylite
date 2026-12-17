import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import ts from "typescript";
const source = ts.transpileModule(
  readFileSync(new URL("../src/api.ts", import.meta.url), "utf8"),
  {
    compilerOptions: {
      module: ts.ModuleKind.ESNext,
      target: ts.ScriptTarget.ES2022,
    },
  },
).outputText;
const api = await import(
  "data:text/javascript;base64," + Buffer.from(source).toString("base64")
);
const tokens = {
  accessToken: "access",
  refreshToken: "refresh",
  tokenType: "Bearer",
  expiresIn: 300,
};
const reply = (value, status = 200) =>
  new Response(JSON.stringify(value), {
    status,
    headers: { "Content-Type": "application/json" },
  });
test("public checkout omits bearer token even when merchant is signed in", async () => {
  api.setSession(tokens);
  globalThis.fetch = async (url, config) => {
    assert.equal(url, "/gateway/invoices/api/public/payment-links/test");
    assert.equal(config.headers.Authorization, undefined);
    return reply({ status: "SENT" });
  };
  assert.equal(
    (
      await api.request("invoices", "/api/public/payment-links/test", {
        public: true,
      })
    ).status,
    "SENT",
  );
});
test("protected payment sends bearer and stable caller-supplied idempotency key", async () => {
  api.setSession(tokens);
  globalThis.fetch = async (url, config) => {
    assert.equal(url, "/gateway/payments/api/payments");
    assert.equal(config.headers.Authorization, "Bearer access");
    assert.equal(config.headers["Idempotency-Key"], "stable");
    assert.ok(config.headers["X-Correlation-Id"]);
    assert.deepEqual(JSON.parse(config.body), { amount: 1000 });
    return reply({ paymentId: "test" }, 201);
  };
  assert.equal(
    (
      await api.request("payments", "/api/payments", {
        method: "POST",
        key: "stable",
        body: { amount: 1000 },
      })
    ).paymentId,
    "test",
  );
});
test("refresh is serialized before concurrent protected reads", async () => {
  api.setSession({ ...tokens, expiresIn: 1 });
  let count = 0;
  globalThis.fetch = async (url, config) => {
    if (url.endsWith("/refresh")) {
      count++;
      assert.equal(config.headers.Authorization, undefined);
      assert.deepEqual(JSON.parse(config.body), { refreshToken: "refresh" });
      return reply({ ...tokens, accessToken: "fresh" });
    }
    assert.equal(config.headers.Authorization, "Bearer fresh");
    return reply({ ok: true });
  };
  await Promise.all([
    api.request("ledger", "/accounts"),
    api.request("payments", "/payments"),
  ]);
  assert.equal(count, 1);
});
test("failed mutation is not automatically retried", async () => {
  api.setSession(tokens);
  let count = 0;
  globalThis.fetch = async () => {
    count++;
    return reply({ code: "BACKEND_UNAVAILABLE", detail: "Try later" }, 503);
  };
  await assert.rejects(
    api.request("payments", "/api/payments", {
      method: "POST",
      key: "stable",
      body: { amount: 1000 },
    }),
    /503/,
  );
  assert.equal(count, 1);
});
test("401 clears session and notifies route guard", async () => {
  let expired = false;
  api.watchExpiry(() => {
    expired = true;
  });
  api.setSession(tokens);
  globalThis.fetch = async () => reply({ code: "UNAUTHORIZED" }, 401);
  await assert.rejects(api.request("ledger", "/accounts"), /401/);
  assert.equal(expired, true);
  await assert.rejects(api.request("ledger", "/accounts"), /Sign in required/);
});
test("JWT claims decode without modifying permissions", () => {
  const claims = {
    userId: "test",
    merchantId: null,
    role: "PLATFORM_ADMIN",
    permissions: ["LEDGER_READ"],
    exp: 123,
  };
  const jwt =
    "header." +
    Buffer.from(JSON.stringify(claims)).toString("base64url") +
    ".signature";
  assert.deepEqual(api.claimsOf(jwt), claims);
});
test("invoice PDFs use authenticated binary responses and reject HTML", async () => {
  api.setSession(tokens);
  globalThis.fetch = async (url, config) => {
    assert.equal(url, "/gateway/invoices/api/invoices/123/pdf");
    assert.equal(config.headers.Authorization, "Bearer access");
    return new Response("%PDF", {
      headers: { "Content-Type": "application/pdf" },
    });
  };
  const download = () =>
    api.request("invoices", "/api/invoices/123/pdf", { pdf: true });
  assert.equal(await (await download()).text(), "%PDF");
  globalThis.fetch = async () => new Response("<html></html>");
  await assert.rejects(download, /did not return a PDF/);
});
