// US2 (FR-006, RN07): só ORGANIZER vê e acessa a área do organizador.
import { expect, test } from "@playwright/test";
import { login, USERS } from "./support";

for (const user of [USERS.participant, USERS.admin]) {
  test(`${user} não vê o atalho e recebe Acesso negado`, async ({ page }) => {
    await login(page, user);
    await expect(page.getByRole("link", { name: "Área do organizador" })).toHaveCount(0);
    await page.goto("/organizer");
    await expect(page.getByRole("heading", { name: "Acesso negado" })).toBeVisible();
  });
}

test("organizador vê o atalho e entra na área", async ({ page }) => {
  await login(page, USERS.organizer);
  await page.getByRole("link", { name: "Área do organizador" }).click();
  await expect(page).toHaveURL(/\/organizer$/);
  await expect(page.getByRole("heading", { name: "Acesso negado" })).toHaveCount(0);
});
