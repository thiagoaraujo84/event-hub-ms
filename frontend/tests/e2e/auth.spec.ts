// US1 (FR-001 a FR-005): login e logout reais pelo Keycloak, com PKCE, nos dois projetos.
import { expect, test } from "@playwright/test";
import { keycloakLogin, login, logout, USERS } from "./support";

test("entrar e sair pelo Keycloak", async ({ page }) => {
  await login(page, USERS.organizer);
  await expect(page.getByText("Otávio Organizador")).toBeVisible();
  await logout(page);
  await expect(page.getByText("Otávio Organizador")).toHaveCount(0);
});

test("o login usa Authorization Code com PKCE S256", async ({ page }) => {
  await page.goto("/");
  const [request] = await Promise.all([
    page.waitForRequest(/\/auth\/realms\/eventhub\/protocol\/openid-connect\/auth/),
    page.getByRole("button", { name: "Entrar" }).click(),
  ]);
  const url = new URL(request.url());
  expect(url.searchParams.get("response_type")).toBe("code");
  expect(url.searchParams.get("client_id")).toBe("eventhub-web");
  expect(url.searchParams.get("code_challenge_method")).toBe("S256");
  expect(url.searchParams.get("code_challenge")).toBeTruthy();
});

test("rota protegida sem sessão leva ao login e volta ao destino", async ({ page }) => {
  await page.goto("/organizer");
  await keycloakLogin(page, USERS.organizer);
  await expect(page).toHaveURL(/\/organizer$/);
  await expect(page.getByRole("button", { name: "Sair" })).toBeVisible();
});

test("depois de sair, a área protegida pede login de novo", async ({ page }) => {
  await login(page, USERS.organizer);
  await logout(page);
  await page.goto("/organizer");
  await expect(page).toHaveURL(/\/auth\/realms\/eventhub\//);
});

test("credenciais inválidas mantêm a pessoa no Keycloak", async ({ page }) => {
  await page.goto("/");
  await page.getByRole("button", { name: "Entrar" }).click();
  await keycloakLogin(page, USERS.organizer, "senha-errada");
  await expect(page).toHaveURL(/\/auth\/realms\/eventhub\//);
  await expect(page.locator("#input-error, .kc-feedback-text, [id*=error]").first()).toBeVisible();
});

test("renovação: token expirado é renovado sem pedir login (cenário 1.5)", async ({ page }) => {
  await page.clock.install();
  await page.goto("/organizer");
  const firstRequest = page.waitForRequest(
    (r) => r.url().includes("/api/") && !!r.headers()["authorization"],
  );
  await keycloakLogin(page, USERS.organizer);
  await expect(page).toHaveURL(/\/organizer$/);
  const before = (await firstRequest).headers()["authorization"];

  // Além do exp do access token (5 min no Keycloak por padrão).
  await page.clock.fastForward("06:00");
  const [after] = await Promise.all([
    page.waitForRequest((r) => r.url().includes("/api/") && !!r.headers()["authorization"]),
    page.reload(),
  ]);
  expect(after.headers()["authorization"]).not.toBe(before);
  await expect(page).not.toHaveURL(/\/auth\/realms\/eventhub\/protocol\/openid-connect\/auth/);
  await expect(page.getByRole("button", { name: "Sair" })).toBeVisible();
});
