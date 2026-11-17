// S14 US3 (sair da fila) e US4 (promoção paga vista sem recarregar), com isolamento entre
// participantes (FR-018). Projeto `integrated` (stack real); complementa o T35.
// Roteiro: specs/010-participant-payment-cancel-ui/quickstart.md §4.
import { expect, test, type Page } from "@playwright/test";
import {
  apiAs,
  createProgramme,
  login,
  logout,
  myRegistration,
  USERS,
  watchContract,
} from "./support";

const SAGA = 30_000;
const card = (page: Page, title: string) => page.getByRole("article", { name: title, exact: true });

async function register(
  page: Page,
  title: string,
  action: "Inscrever-se" | "Entrar na lista de espera",
) {
  await card(page, title).getByRole("button", { name: action }).click();
  await page.getByRole("button", { name: "Confirmar inscrição" }).click();
}

async function cancel(page: Page, title: string, effect: string) {
  await card(page, title).getByRole("button", { name: "Cancelar inscrição" }).click();
  const dialog = page.getByRole("alertdialog", { name: new RegExp(title) });
  await expect(dialog).toContainText(effect);
  await dialog.getByRole("button", { name: "Confirmar cancelamento" }).click();
}

test("sair da fila pela página do evento e ver a promoção paga sem recarregar", async ({
  browser,
}, info) => {
  test.skip(info.project.name !== "integrated", "Só contra o stack real (FR-021).");
  test.setTimeout(240_000);
  const errors: string[] = [];

  // Dois contextos: participante (p1) e segundo participante (p2), com sessões independentes.
  const p1 = await (await browser.newContext()).newPage();
  const p2 = await (await browser.newContext()).newPage();
  watchContract(p1, errors);
  watchContract(p2, errors);

  // Organizador (no contexto de p1, antes de p1 entrar) cria W (gratuita, 1 vaga, fila) e X (paga, 1 vaga, fila).
  await login(p1, USERS.organizer);
  const stamp = Date.now();
  const W = `Fila gratuita ${stamp}`;
  const X = `Fila paga ${stamp}`;
  const prog = await createProgramme(p1, "Fila S14", [
    { key: "W", title: W, price: "0.00", capacity: 1, waitlistEnabled: true },
    { key: "X", title: X, price: "20.00", capacity: 1, waitlistEnabled: true },
  ]);
  await logout(p1);

  // p2 ocupa as duas vagas: W Confirmada, X Aguardando pagamento.
  await login(p2, USERS.participant2);
  await p2.goto(`/event?id=${prog.eventId}`);
  await register(p2, W, "Inscrever-se");
  await expect(card(p2, W).getByText("Confirmada", { exact: true })).toBeVisible();
  await register(p2, X, "Inscrever-se");
  await expect(card(p2, X).getByText("Aguardando pagamento", { exact: true })).toBeVisible();

  // p1 entra nas duas filas.
  await login(p1, USERS.participant);
  await p1.goto(`/event?id=${prog.eventId}`);
  for (const title of [W, X]) {
    await register(p1, title, "Entrar na lista de espera");
    await expect(card(p1, title).getByText("Na lista de espera", { exact: true })).toBeVisible();
  }

  // US3: p1 sai da fila de W pela página do evento; a vaga continua de p2.
  await cancel(p1, W, "Você sairá da lista de espera.");
  await expect(card(p1, W).getByText("Lotada — lista de espera aberta")).toBeVisible();
  await expect(
    card(p1, W).getByRole("button", { name: "Entrar na lista de espera" }),
  ).toBeVisible();

  // Isolamento (FR-018): cada um vê só as próprias inscrições, e a API recusa a alheia com 404.
  const p2InX = (await myRegistration(p2, prog.ids.X))!;
  expect(p2InX.status).toBe("PENDING_PAYMENT");
  await p1.getByRole("link", { name: "Minhas inscrições" }).click();
  await expect(card(p1, X).getByText("Na lista de espera", { exact: true })).toBeVisible();
  await expect(card(p1, X).getByText("Aguardando pagamento", { exact: true })).toHaveCount(0);
  await expect(p1.getByRole("link", { name: "Pagar fatura" })).toHaveCount(0);
  expect((await apiAs(p1, "GET", `/registrations/${p2InX.id}/payment`)).status).toBe(404);
  expect((await apiAs(p1, "POST", `/registrations/${p2InX.id}/cancel`)).status).toBe(404);
  expect((await myRegistration(p2, prog.ids.X))?.status).toBe("PENDING_PAYMENT");
  await p2.getByRole("link", { name: "Minhas inscrições" }).click();
  await expect(card(p2, X).getByText("Aguardando pagamento", { exact: true })).toBeVisible();
  await expect(card(p2, X).getByText("Na lista de espera", { exact: true })).toHaveCount(0);

  // US4: p2 cancela X; p1, com "Minhas inscrições" aberta, vê a promoção sem recarregar.
  await cancel(p2, X, "Sua vaga será liberada e a fatura deixará de valer.");
  await expect(card(p2, X).getByText("Cancelada", { exact: true })).toBeVisible();
  await expect(card(p1, X).getByText("Aguardando pagamento", { exact: true })).toBeVisible({
    timeout: SAGA,
  });
  await expect(card(p1, X).getByText(/^Pagar até /)).toBeVisible();
  await expect(card(p1, X).getByRole("link", { name: "Pagar fatura" })).toBeVisible({
    timeout: SAGA,
  });

  await logout(p2);
  await logout(p1);
  expect(errors, "respostas de /api/ fora do contrato").toEqual([]);
});
