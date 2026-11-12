// Rotas com barra final (/organizer/) levam à mesma página da rota sem barra, preservando a
// consulta. Na exportação estática, /organizer/ é uma pasta; o Nginx respondia 403.
import { expect, test } from "@playwright/test";
import { login, USERS } from "./support";

const ORG = "10000000-0000-4000-8000-000000000001";

test("barra final redireciona para a rota sem barra", async ({ page }) => {
  await login(page, USERS.organizer);

  const response = await page.goto("/organizer/");
  expect(response?.status()).toBe(200);
  await expect(page).toHaveURL(/\/organizer$/);
  await expect(page.getByRole("heading", { name: "Área do organizador" })).toBeVisible();

  await page.goto(`/organizer/events/new/?organizationId=${ORG}`);
  await expect(page).toHaveURL(new RegExp(`/organizer/events/new\\?organizationId=${ORG}$`));
  await expect(page.getByRole("heading", { name: "Novo evento" })).toBeVisible();
});
