// T35 (PRD §13): inscrição paga exibe PENDING_PAYMENT e o link da fatura, só passa a CONFIRMED
// após o resultado do pagamento, e o participante cancela pela UI. Aceite = projeto `integrated`
// (stack real com o stub do Asaas; S14 FR-021). Roteiro: specs/010-participant-payment-cancel-ui/quickstart.md §4.
import { expect, test, type Page } from "@playwright/test";
import { createProgramme, login, logout, USERS, watchContract } from "./support";

const SAGA = 30_000; // Outbox → broker → Pagamentos → Asaas → webhook (quickstart da S4)

const card = (page: Page, title: string) => page.getByRole("article", { name: title, exact: true });

async function register(page: Page, title: string, price: RegExp) {
  await card(page, title).getByRole("button", { name: "Inscrever-se" }).click();
  const dialog = page.getByRole("alertdialog", { name: new RegExp(title) });
  await expect(dialog).toContainText(price);
  await expect(dialog).toContainText(
    "A vaga fica reservada até o prazo de pagamento e só é confirmada após o pagamento aprovado.",
  );
  await dialog.getByRole("button", { name: "Confirmar inscrição" }).click();
}

test("T35: inscrição paga fica Aguardando pagamento, é paga na fatura e só então aparece Confirmada", async ({
  page,
  context,
}, info) => {
  test.skip(info.project.name !== "integrated", "Aceite só contra o stack real (FR-021).");
  test.setTimeout(240_000);
  const contractErrors: string[] = [];
  watchContract(page, contractErrors);

  // 1. Organizador cria P (paga, 5 vagas) e Q (paga, 1 vaga) pela API.
  await login(page, USERS.organizer);
  const stamp = Date.now();
  const P = `Paga ${stamp}`;
  const Q = `Paga para cancelar ${stamp}`;
  const prog = await createProgramme(page, "Semana T35", [
    { key: "P", title: P, price: "25.00", capacity: 5 },
    { key: "Q", title: Q, price: "30.00", capacity: 1 },
  ]);
  await logout(page);

  // 2. Participante inscreve-se em P.
  await login(page, USERS.participant);
  const started = Date.now();
  await page.goto(`/event?id=${prog.eventId}`);
  await register(page, P, /R\$\s25,00/);
  const p = card(page, P);
  await expect(p.getByText("Aguardando pagamento", { exact: true })).toBeVisible();
  await expect(p.getByText(/^Pagar até /)).toBeVisible();
  await expect(p.getByText("4 de 5 vagas livres")).toBeVisible();

  // 3. O link da fatura aparece sozinho (Saga até o stub) e abre em nova aba.
  const link = p.getByRole("link", { name: "Pagar fatura" });
  await expect(link).toBeVisible({ timeout: SAGA });
  const [invoice] = await Promise.all([context.waitForEvent("page"), link.click()]);
  await invoice.waitForLoadState();
  info.annotations.push({
    type: "SC-004",
    description: `página de pagamento aberta ${Math.round((Date.now() - started) / 1000)} s após abrir o evento`,
  });
  await expect(invoice.getByRole("heading", { name: /^Fatura / })).toBeVisible();
  await expect(invoice.getByText("R$ 25,00")).toBeVisible();

  // 4. Abrir a fatura não confirma nada (RN02, SC-002).
  await page.bringToFront();
  await page.waitForTimeout(4_000); // mais de um ciclo da consulta periódica
  await expect(p.getByText("Aguardando pagamento", { exact: true })).toBeVisible();
  await expect(p.getByText("Confirmada", { exact: true })).toHaveCount(0);

  // 5. Paga na fatura do stub; a aba da interface mostra Confirmada sem recarregar (FR-008, FR-009).
  await invoice.getByRole("button", { name: "Pagar" }).click();
  await expect(invoice.getByText("Fatura paga")).toBeVisible();
  await invoice.close();
  await expect(p.getByText("Confirmada", { exact: true })).toBeVisible({ timeout: SAGA });
  await expect(p.getByRole("link", { name: "Ver fatura" })).toBeVisible({ timeout: SAGA });
  await expect(p.getByText(/^Pagar até /)).toHaveCount(0);

  // 6. Q: inscreve-se e cancela enquanto aguarda pagamento (US3, FR-012, FR-013).
  await register(page, Q, /R\$\s30,00/);
  const q = card(page, Q);
  await expect(q.getByText("Aguardando pagamento", { exact: true })).toBeVisible();
  await expect(q.getByText("0 de 1 vagas livres")).toBeVisible();
  const qLink = q.getByRole("link", { name: "Pagar fatura" });
  await expect(qLink).toBeVisible({ timeout: SAGA });
  const oldInvoice = (await qLink.getAttribute("href"))!;
  expect(oldInvoice).toMatch(/\/i\/pay_/);

  await page.getByRole("link", { name: "Minhas inscrições" }).click();
  await expect(page.getByRole("heading", { name: "Minhas inscrições" })).toBeVisible();
  const mine = card(page, Q);
  await mine.getByRole("button", { name: "Cancelar inscrição" }).click();
  const dialog = page.getByRole("alertdialog", { name: new RegExp(Q) });
  await expect(dialog).toContainText("Sua vaga será liberada e a fatura deixará de valer.");
  await dialog.getByRole("button", { name: "Confirmar cancelamento" }).click();
  await expect(mine.getByText("Cancelada", { exact: true })).toBeVisible();
  await expect(mine.getByRole("link", { name: "Pagar fatura" })).toHaveCount(0);

  // 7. A vaga de Q volta e P continua Confirmada.
  await page.goto(`/event?id=${prog.eventId}`);
  await expect(card(page, Q).getByText("1 de 1 vagas livres")).toBeVisible();
  await expect(card(page, P).getByText("Confirmada", { exact: true })).toBeVisible();

  // 8. O link antigo da fatura de Q deixa de valer (Pagamentos remove a cobrança no stub).
  const stale = await context.newPage();
  await expect(async () => {
    await stale.goto(oldInvoice);
    await expect(stale.getByRole("heading", { name: "Fatura inexistente" })).toBeVisible({
      timeout: 1_000,
    });
  }).toPass({ timeout: SAGA, intervals: [1_000, 2_000] });
  await stale.close();

  await logout(page);
  expect(contractErrors, "respostas de /api/ fora do contrato").toEqual([]);
});
