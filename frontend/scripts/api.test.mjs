import test from "node:test";
import assert from "node:assert/strict";
import {readFileSync} from "node:fs";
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
  sessionRef: "session-1",
  absoluteRemainingMs: 36000000,
  idleRemainingMs: 900000,
  idleTimeoutMs: 900000,
  tokenType: "Bearer",
  expiresIn: 300,
};
const reply = (value, status = 200) =>
    new Response(JSON.stringify(value), {
      status,
      headers: {"Content-Type": "application/json"},
    });
test("public checkout omits bearer token even when merchant is signed in",
    async () => {
      api.setSession(tokens);
      globalThis.fetch = async (url, config) => {
        assert.equal(url, "/gateway/invoices/api/public/payment-links/test");
        assert.equal(config.headers.Authorization, undefined);
        return reply({status: "SENT"});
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
test(
    "protected payment sends bearer and stable caller-supplied idempotency key",
    async () => {
      api.setSession(tokens);
      globalThis.fetch = async (url, config) => {
        assert.equal(url, "/gateway/payments/api/payments");
        assert.equal(config.headers.Authorization, "Bearer access");
        assert.equal(config.headers["Idempotency-Key"], "stable");
        assert.ok(config.headers["X-Correlation-Id"]);
        assert.deepEqual(JSON.parse(config.body), {amount: 1000});
        return reply({paymentId: "test"}, 201);
      };
      assert.equal(
          (
              await api.request("payments", "/api/payments", {
                method: "POST",
                key: "stable",
                body: {amount: 1000},
              })
          ).paymentId,
          "test",
      );
    });
test("refresh is serialized before concurrent protected reads", async () => {
  api.setSession({...tokens, expiresIn: 1});
  let count = 0;
  globalThis.fetch = async (url, config) => {
    if (url.endsWith("/refresh")) {
      count++;
      assert.equal(config.headers.Authorization, undefined);
      assert.equal(config.credentials, "same-origin");
      assert.equal(config.headers["X-PayLite-Session"], tokens.sessionRef);
      assert.equal(config.body, undefined);
      return reply({...tokens, accessToken: "fresh"});
    }
    assert.equal(config.headers.Authorization, "Bearer fresh");
    return reply({ok: true});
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
    return reply({code: "BACKEND_UNAVAILABLE", detail: "Try later"}, 503);
  };
  await assert.rejects(
      api.request("payments", "/api/payments", {
        method: "POST",
        key: "stable",
        body: {amount: 1000},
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
  globalThis.fetch = async () => reply({code: "UNAUTHORIZED"}, 401);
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
test("invoice PDFs use authenticated binary responses and reject HTML",
    async () => {
      api.setSession(tokens);
      globalThis.fetch = async (url, config) => {
        assert.equal(url, "/gateway/invoices/api/invoices/123/pdf");
        assert.equal(config.headers.Authorization, "Bearer access");
        return new Response("%PDF", {
          headers: {"Content-Type": "application/pdf"},
        });
      };
      const download = () =>
          api.request("invoices", "/api/invoices/123/pdf", {pdf: true});
      assert.equal(await (await download()).text(), "%PDF");
      globalThis.fetch = async () => new Response("<html></html>");
      await assert.rejects(download, /did not return a PDF/);
    });

const realJwt =
    "header." +
    Buffer.from(
        JSON.stringify({
          userId: "u1",
          role: "MERCHANT_ADMIN",
          merchantId: "m1",
          permissions: ["USER_MANAGE"],
          exp: 9999999999,
        }),
    ).toString("base64url") +
    ".signature";

test(
    "F5 restores via cookie and coalesces protected activity without rotating again",
    async () => {
      api.setSession(null);
      const calls = [];
      globalThis.fetch = async (url, config) => {
        calls.push(url);
        if (url.includes("/auth/browser/")) {
          assert.equal(config.credentials, "same-origin");
          assert.equal(config.headers["X-PayLite-Browser"], "1");
          assert.equal(config.headers.Authorization, undefined);
          assert.equal(config.body, undefined);
          if (url.endsWith("/refresh")) {
            assert.equal(config.headers["X-PayLite-Session"], undefined);
            return reply({
              ...tokens,
              accessToken: realJwt,
              idleRemainingMs: 850000,
            });
          }
          assert.equal(config.headers["X-PayLite-Session"], "session-1");
          return new Response(null, {status: 204});
        }
        assert.equal(config.credentials, "omit");
        assert.equal(config.headers.Authorization, "Bearer " + realJwt);
        return reply({ok: true});
      };
      assert.equal((await api.restoreSession()).userId, "u1");
      await Promise.all([
        api.request("ledger", "/accounts"),
        api.request("payments", "/payments"),
      ]);
      assert.deepEqual(
          calls.map((x) => x.split("/").pop()),
          ["refresh", "activity", "accounts", "payments"],
      );
      await api.signOut();
      assert.ok(calls.at(-1).endsWith("/logout"));
      await assert.rejects(api.request("ledger", "/accounts"),
          /Sign in required/);
    });

test("invalid cookie ends restoration, network outage is retryable",
    async () => {
      api.setSession(null);
      globalThis.fetch = async () => reply({}, 401);
      assert.equal(await api.restoreSession(), null);
      globalThis.fetch = async () => reply({}, 503);
      await assert.rejects(api.restoreSession(), /503/);
    });

test(
    "browser login sends credentials only to Merchant Access and uses no web storage",
    async () => {
      globalThis.fetch = async (url, config) => {
        assert.equal(url, "/gateway/merchant/api/v1/auth/browser/login");
        assert.equal(config.credentials, "same-origin");
        assert.equal(config.headers["X-PayLite-Browser"], "1");
        assert.deepEqual(JSON.parse(config.body), {
          email: "u@example.com",
          password: "synthetic",
        });
        return reply(tokens);
      };
      const result = await api.signIn({
        email: "u@example.com",
        password: "synthetic",
      });
      assert.equal(result.refreshToken, undefined);
    });

test("local timeout prevents requests at the idle and absolute boundaries",
    async () => {
      let calls = 0;
      globalThis.fetch = async () => {
        calls++;
        return reply({});
      };
      for (const field of ["idleRemainingMs", "absoluteRemainingMs"]) {
        api.setSession({...tokens, [field]: 0});
        await assert.rejects(
            api.request("payments", "/payments"),
            /Session expired/,
        );
      }
      assert.equal(calls, 0);
    });

test("one tab cannot silently switch to a different account on renewal",
    async () => {
      api.setSession({...tokens, expiresIn: 1});
      let count = 0;
      globalThis.fetch = async () => {
        count++;
        return reply({...tokens, sessionRef: "other"});
      };
      await assert.rejects(api.request("ledger", "/accounts"),
          /Session changed/);
      assert.equal(count, 1);
    });

test("failed logout does not report success and allows a retry", async () => {
  api.setSession(tokens);
  globalThis.fetch = async () => reply({}, 503);
  await assert.rejects(api.signOut(), /503/);
  let attempts = 0;
  globalThis.fetch = async () => {
    attempts++;
    return new Response(null, {status: 204});
  };
  await api.signOut();
  assert.equal(attempts, 1);
});
