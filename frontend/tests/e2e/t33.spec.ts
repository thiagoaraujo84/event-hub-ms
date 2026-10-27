// T33 (PRD §13): login e logout pelo Keycloak (PKCE) atrás do Nginx; organizador cria e publica
// evento e atividade pela UI; usuário sem o papel não acessa a área do organizador.
// Aceite = projeto `integrated` (stack real, sem dublê). O projeto `mocked` é só evidência
// de desenvolvimento (constituição V).
import { expect, test, type Page } from "@playwright/test";
import { matchPath, validateResponse } from "../contract/validator";
import { login, logout, USERS } from "./support";

/** Digita data e hora (dd/mm/aaaa hh:mm) nos segmentos do campo. */
async function fillDateTime(page: Page, label: string, value: string) {
  const group = page.getByRole("group", { name: label });
  await group.getByRole("spinbutton").first().click();
  await page.keyboard.type(value.replace(/\D/g, ""));
}

test("T33: organizador cria e publica evento e atividade; sem o papel, acesso negado", async ({
  page,
}, info) => {
  const contractErrors: string[] = [];
  if (info.project.name === "integrated") {
    page.on("response", async (response) => {
      const url = new URL(response.url());
      if (!url.pathname.startsWith("/api/")) return;
      const template = matchPath(url.pathname.slice(4));
      const method = response.request().method();
      try {
        if (!template) throw new Error(`${method} ${url.pathname} não existe no contrato`);
        const text = await response.text();
        validateResponse(method, template, response.status(), text ? JSON.parse(text) : undefined);
      } catch (e) {
        contractErrors.push((e as Error).message);
      }
    });
  }

  const title = `Semana de TI E2E ${Date.now()}`;
  const activityTitle = `Oficina E2E ${Date.now()}`;

  // 1. Organizador: evento
  await login(page, USERS.organizer);
  await page.getByRole("link", { name: "Área do organizador" }).click();
  await page.getByRole("link", { name: "Novo evento" }).click();
  await page.getByRole("textbox", { name: "Título" }).fill(title);
  await page
    .getByRole("textbox", { name: "Descrição pública" })
    .fill("Evento criado pelo teste T33.");
  await fillDateTime(page, "Início", "01/03/2027 09:00");
  await fillDateTime(page, "Término", "03/03/2027 18:00");
  await page.getByRole("button", { name: "Salvar" }).click();

  await expect(page.getByRole("heading", { name: title })).toBeVisible();
  await expect(page.getByText("Rascunho").first()).toBeVisible();
  await page.getByRole("button", { name: "Publicar" }).click();
  await page.getByRole("button", { name: "Confirmar publicação" }).click();
  await expect(page.getByText("Publicado").first()).toBeVisible();

  // 2. Organizador: atividade gratuita
  await page.getByRole("link", { name: "Nova atividade" }).click();
  await page.getByRole("textbox", { name: "Título" }).fill(activityTitle);
  await fillDateTime(page, "Início", "01/03/2027 09:00");
  await fillDateTime(page, "Término", "01/03/2027 12:00");
  await page.getByRole("textbox", { name: "Preço (R$)" }).fill("0");
  await page.getByRole("textbox", { name: "Capacidade" }).fill("30");
  await fillDateTime(page, "Abertura das inscrições", "10/01/2027 09:00");
  await fillDateTime(page, "Encerramento das inscrições", "28/02/2027 18:00");
  await page.getByRole("button", { name: "Salvar" }).click();

  const row = page.getByRole("row").filter({ hasText: activityTitle });
  await expect(row).toBeVisible();
  await expect(row.getByText("Gratuita")).toBeVisible();
  await expect(row.getByText("Rascunho")).toBeVisible();
  await row.getByRole("button", { name: "Publicar" }).click();
  await page.getByRole("button", { name: "Confirmar publicação" }).click();
  await expect(row.getByText("Publicado")).toBeVisible();

  // 3. Logout; participante e administrador não acessam a área
  await logout(page);
  for (const user of [USERS.participant, USERS.admin]) {
    await login(page, user);
    await page.goto("/organizer");
    await expect(page.getByRole("heading", { name: "Acesso negado" })).toBeVisible();
    await page.goto("/");
    await logout(page);
  }

  expect(contractErrors, "respostas de /api/ fora do contrato").toEqual([]);
});
