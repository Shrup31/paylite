import { defineConfig, loadEnv } from "vite";
import react from "@vitejs/plugin-react";
import tailwind from "@tailwindcss/vite";
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), "");
  const defaults = {
    merchant: "8081",
    payments: "8082",
    ledger: "8083",
    invoices: "8086",
    assistant: "8000",
  };
  const proxy = Object.fromEntries(
    Object.entries(defaults).map(([service, port]) => {
      const prefix = "/gateway/" + service;
      return [
        prefix,
        {
          target:
            env["PAYLITE_" + service.toUpperCase() + "_URL"] ||
            "http://127.0.0.1:" + port,
          changeOrigin: true,
          rewrite: (path: string) => path.slice(prefix.length),
        },
      ];
    }),
  );
  return {
    plugins: [react(), tailwind()],
    server: { port: 5173, strictPort: true, proxy },
    preview: { port: 4173, proxy },
  };
});
