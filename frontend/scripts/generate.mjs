import { execFileSync } from "node:child_process";
import { mkdirSync } from "node:fs";
const files = {
  merchant: "merchant-access-api-v1",
  payments: "payments-api-v1",
  ledger: "ledger-api-v1",
  invoices: "invoices",
  assistant: "ai-assistant-api-v1",
};
mkdirSync("src/types", { recursive: true });
for (const [name, file] of Object.entries(files))
  execFileSync(
    process.execPath,
    [
      "node_modules/openapi-typescript/bin/cli.js",
      "contracts/" + file + ".yaml",
      "-o",
      "src/types/" + name + ".ts",
    ],
    { stdio: "inherit" },
  );
