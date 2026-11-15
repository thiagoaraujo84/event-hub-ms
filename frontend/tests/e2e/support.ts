import { expect, type Page } from "@playwright/test";
import { matchPath, validateResponse, validateStatus } from "../contract/validator";

export const USERS = {
  organizer: "organizer@eventhub.local",
  participant: "participant@eventhub.local",
  participant2: "participant2@eventhub.local",
  admin: "admin@eventhub.local",
} as const;

/**
 * Valida toda resposta /api/* da página contra o contrato do serviço que a serve (roteamento do
 * Gateway: Pagamentos para /registrations/{id}/payment, Inscrições ou Núcleo; S14 research R7).
 * Os erros vão para `errors`; o teste os confere no fim.
 * Se a página navegou antes de o corpo ser lido (o navegador o descarta), confere só a operação
 * e o status: não há corpo a validar, e isso não é divergência de contrato.
 */
export function watchContract(page: Page, errors: string[]) {
  page.on("response", async (response) => {
    const url = new URL(response.url());
    if (!url.pathname.startsWith("/api/")) return;
    const concrete = url.pathname.slice(4);
    const match = matchPath(concrete);
    const method = response.request().method();
    try {
      if (!match) throw new Error(`${method} ${url.pathname} não existe nos contratos`);
      let text: string;
      try {
        text = await response.text();
      } catch (e) {
        if (!/navigated away|No resource with given identifier/.test((e as Error).message)) throw e;
        validateStatus(method, match.template, response.status(), match.contract);
        return;
      }
      validateResponse(
        method,
        match.template,
        response.status(),
        text ? JSON.parse(text) : undefined,
        match.contract,
      );
    } catch (e) {
      errors.push((e as Error).message);
    }
  });
}

/**
 * Chama a API pública de dentro da página, com o access token da sessão OIDC da pessoa logada
 * (sessionStorage `oidc.user:*`). Prova que o fluxo é exercitável pela API (RI01) sem
 * credencial administrativa nem cliente com direct grant (S13 research R11).
 */
export async function apiAs<T = unknown>(
  page: Page,
  method: "GET" | "POST" | "PUT",
  path: string,
  body?: unknown,
  headers: Record<string, string> = {},
): Promise<{ status: number; json: T }> {
  return page.evaluate(
    async ({ method, path, body, headers }) => {
      const key = Object.keys(sessionStorage).find((k) => k.startsWith("oidc.user:"));
      const token = key ? JSON.parse(sessionStorage.getItem(key)!).access_token : undefined;
      if (!token) throw new Error("Sem sessão OIDC na página.");
      const response = await fetch(`/api${path}`, {
        method,
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: "application/json",
          ...(body !== undefined && { "Content-Type": "application/json" }),
          ...headers,
        },
        body: body === undefined ? undefined : JSON.stringify(body),
      });
      const text = await response.text();
      return { status: response.status, json: text ? JSON.parse(text) : undefined };
    },
    { method, path, body, headers },
  );
}

interface MyRegistration {
  id: string;
  activityId: string;
  status: string;
  expiresAt?: string;
}

/** A inscrição ativa da pessoa logada na atividade (para guardar o `id` nos testes da S14). */
export async function myRegistration(
  page: Page,
  activityId: string,
): Promise<MyRegistration | undefined> {
  const { json } = await apiAs<MyRegistration[]>(page, "GET", "/registrations");
  return json.find(
    (r) =>
      r.activityId === activityId &&
      ["WAITLISTED", "PENDING_PAYMENT", "CONFIRMED"].includes(r.status),
  );
}

/** Espera a réplica de Inscrições conhecer a atividade (até 30 s, contrato de Inscrições). */
export async function waitAvailability(page: Page, activityId: string, timeoutMs = 30_000) {
  await expect
    .poll(async () => (await apiAs(page, "GET", `/activities/${activityId}/availability`)).status, {
      timeout: timeoutMs,
      intervals: [500, 1000],
    })
    .toBe(200);
}

function password(): string {
  const value = process.env.SEED_USER_PASSWORD;
  if (!value) throw new Error("Defina SEED_USER_PASSWORD (ou crie o .env na raiz do repositório).");
  return value;
}

/** Preenche a tela de login do Keycloak (realm eventhub). */
export async function keycloakLogin(page: Page, username: string, pass = password()) {
  // Com o stack recém-criado, a primeira página do Keycloak pode levar mais de 5 s (aquecimento).
  await expect(page).toHaveURL(/\/auth\/realms\/eventhub\//, { timeout: 20_000 });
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
