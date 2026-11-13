import { expect, type Page } from "@playwright/test";

export const USERS = {
  organizer: "organizer@eventhub.local",
  participant: "participant@eventhub.local",
  admin: "admin@eventhub.local",
} as const;

function password(): string {
  const value = process.env.SEED_USER_PASSWORD;
  if (!value) throw new Error("Defina SEED_USER_PASSWORD (ou crie o .env na raiz do repositório).");
  return value;
}

/** Preenche a tela de login do Keycloak (realm eventhub). */
export async function keycloakLogin(page: Page, username: string, pass = password()) {
  await expect(page).toHaveURL(/\/auth\/realms\/eventhub\//);
  await page.locator("#username").fill(username);
  await page.locator("#password").fill(pass);
  await page.locator("#kc-login").click();
}

/** Entra pela página inicial e espera a identificação aparecer. */
export async function login(page: Page, username: string) {
  await page.goto("/");
  await page.getByRole("button", { name: "Entrar" }).click();
  await keycloakLogin(page, username);
  await expect(page.getByRole("button", { name: "Sair" })).toBeVisible();
}

/**
 * Sai e espera a volta do Keycloak. "Entrar" aparece antes do redirect terminar (a sessão local
 * é apagada primeiro); navegar nesse intervalo aborta o redirect (net::ERR_ABORTED).
 */
export async function logout(page: Page) {
  const returned = page.waitForEvent("load");
  await page.getByRole("button", { name: "Sair" }).click();
  await returned;
  await expect(page.getByRole("button", { name: "Entrar" })).toBeVisible();
}
