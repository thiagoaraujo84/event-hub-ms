// T34 (PRD §13): participante consulta atividades e disponibilidade, inscreve-se em atividade
// gratuita e vê CONFIRMED; atividade lotada exibe indisponibilidade. Aceite = projeto
// `integrated` (stack real, sem dublê; S13 FR-022). Roteiro: specs/008-participant-web-ui/quickstart.md §3.
import { expect, test, type Page } from "@playwright/test";
import { apiAs, login, logout, USERS, waitAvailability, watchContract } from "./support";

const DEMO_ORG = "10000000-0000-4000-8000-000000000001";
const HOUR = 3_600_000;
const at = (offsetMs: number) => new Date(Date.now() + offsetMs).toISOString();

interface Created {
  eventId: string;
  eventTitle: string;
  A: { id: string; title: string };
  B: { id: string; title: string };
  C: { id: string; title: string };
  D: { id: string; title: string };
}

/** Como organizador, pela API de dentro do navegador (research R11). */
async function createProgramme(page: Page): Promise<Created> {
  const stamp = Date.now();
  const eventTitle = `Semana T34 ${stamp}`;
  const event = await apiAs<{ eventId: string }>(
    page,
    "POST",
    `/organizations/${DEMO_ORG}/events`,
    {
      title: eventTitle,
      description: "Evento criado pelo teste T34.",
      startsAt: at(48 * HOUR),
      endsAt: at(96 * HOUR),
    },
  );
  expect(event.status).toBe(201);
  const { eventId } = event.json;
  expect((await apiAs(page, "POST", `/events/${eventId}/publish`)).status).toBe(200);

  const activity = async (
    n: number,
    title: string,
    price: string,
    capacity: number,
    waitlistEnabled: boolean,
  ) => {
    const created = await apiAs<{ activityId: string }>(
      page,
      "POST",
      `/events/${eventId}/activities`,
      {
        title,
        startsAt: at((49 + n) * HOUR),
        endsAt: at((50 + n) * HOUR),
        price,
        capacity,
        registrationOpensAt: at(-HOUR),
        registrationClosesAt: at(48 * HOUR),
        waitlistEnabled,
      },
    );
    expect(created.status).toBe(201);
    const id = created.json.activityId;
    expect((await apiAs(page, "POST", `/activities/${id}/publish`)).status).toBe(200);
    return { id, title };
  };

  const A = await activity(1, `Gratuita ${stamp}`, "0.00", 5, false);
  const B = await activity(2, `Lotada ${stamp}`, "0.00", 1, false);
  const C = await activity(3, `Com fila ${stamp}`, "0.00", 1, true);
  const D = await activity(4, `Paga ${stamp}`, "25.00", 5, false);
  for (const a of [A, B, C, D]) await waitAvailability(page, a.id);
  return { eventId, eventTitle, A, B, C, D };
}

const card = (page: Page, title: string) => page.getByRole("article", { name: title, exact: true });

async function register(
  page: Page,
  title: string,
  action: "Inscrever-se" | "Entrar na lista de espera",
) {
  await card(page, title).getByRole("button", { name: action }).click();
  await page.getByRole("button", { name: "Confirmar inscrição" }).click();
}

test("T34: participante consulta, inscreve-se em gratuita e vê Confirmada; lotada aparece indisponível", async ({
  page,
}, info) => {
  test.skip(info.project.name !== "integrated", "Aceite só contra o stack real (FR-022).");
  test.setTimeout(180_000);
  const contractErrors: string[] = [];
  watchContract(page, contractErrors);

  // 1. Organizador cria a programação pela API; não vê ações de participante.
  await login(page, USERS.organizer);
  const p = await createProgramme(page);
  await page.goto(`/event?id=${p.eventId}`);
  await expect(card(page, p.A.title)).toBeVisible();
  await expect(page.getByRole("button", { name: "Inscrever-se" })).toHaveCount(0);
  await expect(page.getByRole("link", { name: "Minhas inscrições" })).toHaveCount(0);
  await logout(page);

  // 2. Segundo participante ocupa a única vaga de B e de C.
  await login(page, USERS.participant2);
  await page.goto(`/event?id=${p.eventId}`);
  for (const a of [p.B, p.C]) {
    await register(page, a.title, "Inscrever-se");
    await expect(card(page, a.title).getByText("Confirmada", { exact: true })).toBeVisible();
  }
  await logout(page);

  // 3. Participante: programação -> evento -> atividades.
  await login(page, USERS.participant);
  const started = Date.now();
  await expect(page.getByRole("heading", { name: "Programação" })).toBeVisible();
  await page.getByRole("link", { name: p.eventTitle }).click();
  await expect(page.getByRole("heading", { name: p.eventTitle })).toBeVisible();

  // A: gratuita com vaga -> Confirmada e uma vaga a menos (T34)
  const A = card(page, p.A.title);
  await expect(A.getByText("Gratuita", { exact: true })).toBeVisible();
  await expect(A.getByText("5 de 5 vagas livres")).toBeVisible();
  await register(page, p.A.title, "Inscrever-se");
  await expect(A.getByText("Confirmada", { exact: true })).toBeVisible();
  await expect(A.getByText("4 de 5 vagas livres")).toBeVisible();
  info.annotations.push({
    type: "SC-002",
    description: `inscrição concluída ${Math.round((Date.now() - started) / 1000)} s após a página inicial`,
  });

  // B: lotada, sem lista de espera -> indisponível (T34)
  const B = card(page, p.B.title);
  await expect(B.getByText("Lotada", { exact: true })).toBeVisible();
  await expect(B.getByText("0 de 1 vagas livres")).toBeVisible();
  await expect(B.getByRole("button")).toHaveCount(0);

  // D: paga -> preço e, desde a S14, a ação de inscrição (sem clicar; o fluxo pago é o T35)
  const D = card(page, p.D.title);
  await expect(D.getByText(/R\$\s25,00/)).toBeVisible();
  await expect(D.getByRole("button", { name: "Inscrever-se" })).toBeVisible();

  // C: lotada com lista de espera -> entra na fila (US3)
  const C = card(page, p.C.title);
  await expect(C.getByText("Lotada — lista de espera aberta")).toBeVisible();
  await register(page, p.C.title, "Entrar na lista de espera");
  await expect(C.getByText("Na lista de espera", { exact: true })).toBeVisible();

  // Minhas inscrições: só as próprias (US4, SC-006)
  await page.getByRole("link", { name: "Minhas inscrições" }).click();
  await expect(page.getByRole("heading", { name: "Minhas inscrições" })).toBeVisible();
  const row = (title: string) => page.getByRole("listitem").filter({ hasText: title });
  await expect(row(p.A.title).getByText("Confirmada", { exact: true })).toBeVisible();
  await expect(row(p.C.title).getByText("Na lista de espera", { exact: true })).toBeVisible();
  await expect(row(p.B.title)).toHaveCount(0);
  await logout(page);

  // 4. Segundo participante: só as próprias; depois libera a vaga de C pela API.
  await login(page, USERS.participant2);
  await page.getByRole("link", { name: "Minhas inscrições" }).click();
  await expect(row(p.B.title).getByText("Confirmada", { exact: true })).toBeVisible();
  await expect(row(p.C.title).getByText("Confirmada", { exact: true })).toBeVisible();
  await expect(row(p.A.title)).toHaveCount(0);
  const mine = await apiAs<{ id: string; activityId: string }[]>(page, "GET", "/registrations");
  const inC = mine.json.find((r) => r.activityId === p.C.id)!;
  expect((await apiAs(page, "POST", `/registrations/${inC.id}/cancel`)).status).toBe(200);
  await logout(page);

  // 5. Participante promovido: ao abrir o evento de novo, C aparece Confirmada (US3).
  await login(page, USERS.participant);
  await page.goto(`/event?id=${p.eventId}`);
  await expect(card(page, p.C.title).getByText("Confirmada", { exact: true })).toBeVisible();
  await logout(page);

  expect(contractErrors, "respostas de /api/ fora do contrato").toEqual([]);
});
