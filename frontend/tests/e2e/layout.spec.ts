// T061: telas utilizáveis em 360 px (sem rolagem horizontal da página) e formulário
// navegável por teclado.
import { expect, test } from "@playwright/test";
import { apiAs, createProgramme, login, logout, myRegistration, USERS } from "./support";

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

test("S13, 360 px: programação, evento e Minhas inscrições sem rolagem horizontal", async ({
  page,
}) => {
  await login(page, USERS.organizer);
  const at = (h: number) => new Date(Date.now() + h * 3_600_000).toISOString();
  const event = await apiAs<{ eventId: string }>(page, "POST", `/organizations/${ORG}/events`, {
    title: `Evento com um título bem comprido para testar a quebra de linha ${Date.now()}`,
    description: "Layout em 360 px.",
    startsAt: at(48),
    endsAt: at(96),
  });
  await apiAs(page, "POST", `/events/${event.json.eventId}/publish`);
  const activity = await apiAs<{ activityId: string }>(
    page,
    "POST",
    `/events/${event.json.eventId}/activities`,
    {
      title: "Atividade com título comprido para verificar a quebra em telas estreitas",
      startsAt: at(50),
      endsAt: at(52),
      price: "0.00",
      capacity: 10,
      registrationOpensAt: at(-1),
      registrationClosesAt: at(49),
      waitlistEnabled: true,
    },
  );
  await apiAs(page, "POST", `/activities/${activity.json.activityId}/publish`);
  await logout(page);

  await login(page, USERS.participant);
  for (const path of ["/", `/event?id=${event.json.eventId}`, "/registrations"]) {
    await page.goto(path);
    await page.waitForLoadState("networkidle");
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    expect(overflow, `rolagem horizontal em ${path}`).toBeLessThanOrEqual(0);
  }
});

test("S14, 360 px: inscrição aguardando pagamento (prazo e link) e confirmada com Cancelar", async ({
  page,
}, info) => {
  test.skip(info.project.name !== "integrated", "Precisa de Pagamentos e do stub (stack real).");
  test.setTimeout(120_000);
  await login(page, USERS.organizer);
  const paidTitle = `Workshop pago com título comprido para quebrar a linha ${Date.now()}`;
  const freeTitle = `Oficina gratuita com título comprido para quebrar a linha ${Date.now()}`;
  const prog = await createProgramme(page, "Layout S14", [
    { key: "paid", title: paidTitle, price: "25.00", capacity: 5 },
    { key: "free", title: freeTitle, price: "0.00", capacity: 5 },
  ]);
  await logout(page);

  await login(page, USERS.participant);
  for (const key of ["paid", "free"])
    expect(
      (
        await apiAs(
          page,
          "POST",
          "/registrations",
          { activityId: prog.ids[key] },
          {
            "Idempotency-Key": crypto.randomUUID(),
          },
        )
      ).status,
    ).toBe(201);
  expect((await myRegistration(page, prog.ids.paid))?.status).toBe("PENDING_PAYMENT");

  await page.goto("/registrations");
  const paid = page.getByRole("article", { name: paidTitle, exact: true });
  await expect(paid.getByRole("link", { name: "Pagar fatura" })).toBeVisible({ timeout: 30_000 });
  await expect(paid.getByText(/^Pagar até /)).toBeVisible();
  await expect(
    page.getByRole("article", { name: freeTitle, exact: true }).getByRole("button", {
      name: "Cancelar inscrição",
    }),
  ).toBeVisible();
  for (const path of ["/registrations", `/event?id=${prog.eventId}`]) {
    if (path !== "/registrations") await page.goto(path);
    await expect(page.getByRole("button", { name: "Cancelar inscrição" }).first()).toBeVisible();
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    expect(overflow, `rolagem horizontal em ${path}`).toBeLessThanOrEqual(0);
  }
  await logout(page);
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
