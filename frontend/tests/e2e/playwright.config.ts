import { defineConfig, devices } from "@playwright/test";
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";

// A senha dos usuários de seed vem do ambiente ou do .env da raiz (não versionado),
// nunca do código (SC-006).
const rootEnv = resolve(__dirname, "../../../.env");
if (!process.env.SEED_USER_PASSWORD && existsSync(rootEnv)) {
  const line = readFileSync(rootEnv, "utf8")
    .split(/\r?\n/)
    .find((l) => l.startsWith("SEED_USER_PASSWORD="));
  if (line) process.env.SEED_USER_PASSWORD = line.slice("SEED_USER_PASSWORD=".length).trim();
}

export default defineConfig({
  testDir: ".",
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [["list"]],
  use: {
    ...devices["Desktop Chrome"],
    locale: "pt-BR",
    timezoneId: "America/Fortaleza",
    trace: "retain-on-failure",
  },
  projects: [
    {
      // Evidência de desenvolvimento: next dev + dublê MSW + Keycloak real. Não é aceite.
      name: "mocked",
      use: { baseURL: "http://localhost:3000" },
    },
    {
      // Aceite do T33: stack real atrás do Nginx, sem dublê (constituição V).
      name: "integrated",
      use: { baseURL: "http://localhost:8080" },
    },
  ],
  webServer: process.argv.includes("--project=mocked")
    ? {
        command: "npm run dev",
        cwd: resolve(__dirname, "../.."),
        url: "http://localhost:3000",
        reuseExistingServer: true,
        timeout: 120_000,
      }
    : undefined,
});
