// Corrigir um campo com erro e clicar direto em Salvar deve salvar no primeiro clique.
// O erro só some quando o campo perde o foco (mousedown no botão); se a mensagem liberar
// espaço, o botão sobe antes do mouseup e o clique se perde. O clique vai direto ao botão,
// sem Tab antes, como faria uma pessoa.
import { expect, test, type Page } from "@playwright/test";
import { login, USERS } from "./support";

async function fillDateTime(page: Page, label: string, value: string) {
  const group = page.getByRole("group", { name: label });
  await group.getByRole("spinbutton").first().click();
  await page.keyboard.type(value.replace(/\D/g, ""));
}

test("corrigir campos com erro e salvar no primeiro clique (evento e atividade)", async ({
  page,
}) => {
  const title = `Correção E2E ${Date.now()}`;
  const activityTitle = `Oficina correção E2E ${Date.now()}`;
  await login(page, USERS.organizer);
  await page.getByRole("link", { name: "Área do organizador" }).click();
  await page.getByRole("link", { name: "Novo evento" }).click();

  // Evento: término antes do início, depois corrigido (DateField).
  await page.getByRole("textbox", { name: "Título" }).fill(title);
  await page.getByRole("textbox", { name: "Descrição pública" }).fill("Correção de campo.");
  await fillDateTime(page, "Início", "03/03/2027 18:00");
  await fillDateTime(page, "Término", "01/03/2027 09:00");
  await page.getByRole("button", { name: "Salvar" }).click();
  await expect(page.getByText("O término deve ser posterior ao início.")).toBeVisible();

  await fillDateTime(page, "Início", "01/03/2027 09:00");
  await fillDateTime(page, "Término", "03/03/2027 18:00");
  await page.getByRole("button", { name: "Salvar" }).click();
  await expect(page.getByRole("heading", { name: title })).toBeVisible();

  // Atividade: preço e capacidade inválidos, depois corrigidos (TextField e NumberField).
  await page.getByRole("link", { name: "Nova atividade" }).click();
  await page.getByRole("textbox", { name: "Título" }).fill(activityTitle);
  await fillDateTime(page, "Início", "01/03/2027 09:00");
  await fillDateTime(page, "Término", "01/03/2027 12:00");
  await page.getByRole("textbox", { name: "Preço (R$)" }).fill("-1");
  await page.getByRole("textbox", { name: "Capacidade" }).fill("0");
  await fillDateTime(page, "Abertura das inscrições", "10/01/2027 09:00");
  await fillDateTime(page, "Encerramento das inscrições", "28/02/2027 18:00");
  await page.getByRole("button", { name: "Salvar" }).click();
  await expect(page.getByText("Informe um preço maior ou igual a zero.")).toBeVisible();
  await expect(page.getByText("A capacidade deve ser no mínimo 1.")).toBeVisible();

  await page.getByRole("textbox", { name: "Capacidade" }).fill("30");
  await page.getByRole("textbox", { name: "Preço (R$)" }).fill("0");
  await page.getByRole("button", { name: "Salvar" }).click();
  await expect(page.getByRole("row").filter({ hasText: activityTitle })).toBeVisible();
});
