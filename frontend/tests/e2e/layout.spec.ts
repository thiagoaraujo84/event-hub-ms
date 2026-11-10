// T061: telas utilizáveis em 360 px (sem rolagem horizontal da página) e formulário
// navegável por teclado.
import { expect, test } from "@playwright/test";
import { login, USERS } from "./support";

const ORG = "10000000-0000-4000-8000-000000000001";

test.use({ viewport: { width: 360, height: 740 } });

test("360 px: sem rolagem horizontal da página", async ({ page }) => {
  await login(page, USERS.organizer);
  for (const path of [
    "/",
    "/organizer",
    `/organizer/events/new?organizationId=${ORG}`,
    "/forbidden",
  ]) {
    await page.goto(path);
    await page.waitForLoadState("networkidle");
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    expect(overflow, `rolagem horizontal em ${path}`).toBeLessThanOrEqual(0);
  }
});

test("formulário de evento navegável por teclado, com rótulos acessíveis", async ({ page }) => {
  await login(page, USERS.organizer);
  await page.goto(`/organizer/events/new?organizationId=${ORG}`);
  const title = page.getByRole("textbox", { name: "Título" });
  await title.focus();
  await page.keyboard.type("Evento via teclado");
  await page.keyboard.press("Tab");
  await expect(page.getByRole("textbox", { name: "Descrição pública" })).toBeFocused();
  for (const label of ["Início", "Término"])
    await expect(page.getByRole("group", { name: label }).first()).toBeVisible();
  await expect(page.getByRole("button", { name: "Salvar" })).toBeVisible();
});
