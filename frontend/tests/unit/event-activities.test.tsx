import { act, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, describe, expect, it, vi } from "vitest";
import { EventActivities } from "@/components/EventActivities";
import { db } from "../../mocks/db";
import { approvePayment } from "../../mocks/handlers";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import {
  addActivity,
  addEvent,
  addPayment,
  addRegistration,
  hours,
  invoiceUrlOf,
  iso,
} from "../fixtures";
import { organizerToken, participantToken, SEED } from "../helpers";

const card = (title: string) => screen.findByRole("article", { name: title });

describe("EventActivities — consulta (US1)", () => {
  it("mostra o evento e cada atividade com horário, preço, vagas e janela", async () => {
    const event = addEvent({ title: "Semana de TI" });
    addActivity(event, { title: "Oficina", capacity: 5 });
    addActivity(event, { title: "Workshop", price: "25.00" });
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });

    expect(await screen.findByRole("heading", { name: "Semana de TI" })).toBeInTheDocument();
    const oficina = within(await card("Oficina"));
    expect(oficina.getByText("Gratuita")).toBeInTheDocument();
    expect(await oficina.findByText("5 de 5 vagas livres")).toBeInTheDocument();
    expect(oficina.getByText(/Inscrições de .+ até .+/)).toBeInTheDocument();
    const workshop = within(await card("Workshop"));
    expect(workshop.getByText("R$ 25,00")).toBeInTheDocument();
    // S14: atividade paga oferece a inscrição como a gratuita (research R2)
    expect(await workshop.findByRole("button", { name: "Inscrever-se" })).toBeInTheDocument();
  });

  it("lotada sem lista de espera aparece como Lotada, sem ação", async () => {
    const event = addEvent();
    const full = addActivity(event, { title: "Palestra", capacity: 1 });
    addRegistration(full, SEED.participant2);
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const palestra = within(await card("Palestra"));
    expect(await palestra.findByText("Lotada", { exact: true })).toBeInTheDocument();
    expect(palestra.getByText("0 de 1 vagas livres")).toBeInTheDocument();
    expect(palestra.queryByRole("button")).not.toBeInTheDocument();
  });

  it("fora da janela: ainda não abertas (com a data) ou encerradas", async () => {
    const event = addEvent();
    addActivity(event, { title: "Futura", registrationOpensAt: iso(hours(2)) });
    addActivity(event, {
      title: "Fechada",
      registrationOpensAt: iso(-hours(48)),
      registrationClosesAt: iso(-hours(1)),
    });
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    expect(
      await within(await card("Futura")).findByText(/^Inscrições abrem em /),
    ).toBeInTheDocument();
    expect(
      await within(await card("Fechada")).findByText("Inscrições encerradas"),
    ).toBeInTheDocument();
  });

  it("disponibilidade 404 vira 'em atualização' e Recarregar busca de novo (FR-005)", async () => {
    const event = addEvent();
    const activity = addActivity(event, { title: "Recém-publicada" });
    let replicated = false;
    server.use(
      http.get("*/api/activities/:id/availability", ({ params }) =>
        replicated
          ? HttpResponse.json({
              activityId: params.id,
              capacity: activity.capacity,
              reserved: 0,
              registrationOpensAt: activity.registrationOpensAt,
              registrationClosesAt: activity.registrationClosesAt,
            })
          : HttpResponse.json(
              { type: "https://eventhub.local/problems/not-found", title: "x", status: 404 },
              { status: 404 },
            ),
      ),
    );
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const c = within(await card("Recém-publicada"));
    expect(await c.findByText("Disponibilidade em atualização")).toBeInTheDocument();
    expect(c.queryByRole("button", { name: "Inscrever-se" })).not.toBeInTheDocument();
    replicated = true;
    await userEvent.click(c.getByRole("button", { name: "Recarregar" }));
    expect(await c.findByText("5 de 5 vagas livres")).toBeInTheDocument();
  });

  it("erro em uma disponibilidade não esconde as demais atividades", async () => {
    const event = addEvent();
    const broken = addActivity(event, { title: "Com erro" });
    addActivity(event, { title: "Normal" });
    server.use(
      http.get(
        `*/api/activities/${broken.activityId}/availability`,
        () => new HttpResponse(null, { status: 500 }),
      ),
    );
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const c = within(await card("Com erro"));
    expect(await c.findByText("Disponibilidade indisponível no momento")).toBeInTheDocument();
    expect(c.getByRole("button", { name: "Tentar de novo" })).toBeInTheDocument();
    expect(
      await within(await card("Normal")).findByText("5 de 5 vagas livres"),
    ).toBeInTheDocument();
  });

  it("atividade já terminada fica em Encerradas, recolhida", async () => {
    const event = addEvent({ startsAt: iso(-hours(48)), endsAt: iso(hours(48)) });
    addActivity(event, { title: "Hoje cedo", startsAt: iso(-hours(4)), endsAt: iso(-hours(2)) });
    addActivity(event, { title: "Amanhã" });
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    expect(await card("Amanhã")).toBeVisible();
    const trigger = screen.getByRole("button", { name: /Encerradas/ });
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    await userEvent.click(trigger);
    expect(await card("Hoje cedo")).toBeVisible();
  });

  it("evento inexistente ou não publicado: Evento não encontrado", async () => {
    renderWithAuth(<EventActivities eventId={crypto.randomUUID()} />, {
      token: participantToken(),
    });
    expect(await screen.findByText("Evento não encontrado.")).toBeInTheDocument();
    expect(db.registrations).toHaveLength(0);
  });
});

describe("EventActivities — inscrição gratuita (US2)", () => {
  it("participante inscreve-se: vê Confirmada e uma vaga a menos (FR-010)", async () => {
    const event = addEvent();
    addActivity(event, { title: "Oficina", capacity: 5 });
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const c = within(await card("Oficina"));
    expect(await c.findByText("5 de 5 vagas livres")).toBeInTheDocument();
    await userEvent.click(c.getByRole("button", { name: "Inscrever-se" }));
    await userEvent.click(await screen.findByRole("button", { name: "Confirmar inscrição" }));
    expect(await c.findByText("Confirmada")).toBeInTheDocument();
    expect(await c.findByText("4 de 5 vagas livres")).toBeInTheDocument();
    expect(c.queryByRole("button", { name: "Inscrever-se" })).not.toBeInTheDocument();
  });

  it("inscrição ativa existente aparece no lugar da ação (FR-013)", async () => {
    const event = addEvent();
    const a = addActivity(event, { title: "Oficina" });
    addRegistration(a, SEED.participant, "WAITLISTED");
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const c = within(await card("Oficina"));
    expect(await c.findByText("Na lista de espera")).toBeInTheDocument();
    expect(c.queryByRole("button", { name: "Inscrever-se" })).not.toBeInTheDocument();
  });

  it("recusa por lotação recarrega a disponibilidade (FR-011)", async () => {
    const event = addEvent();
    const a = addActivity(event, { title: "Oficina", capacity: 1 });
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const c = within(await card("Oficina"));
    await userEvent.click(await c.findByRole("button", { name: "Inscrever-se" }));
    addRegistration(a, SEED.participant2); // outra pessoa ocupou a vaga enquanto decidia
    await userEvent.click(await screen.findByRole("button", { name: "Confirmar inscrição" }));
    expect(await c.findByText("Esta atividade lotou.")).toBeInTheDocument();
    expect(await c.findByText("Lotada", { exact: true })).toBeInTheDocument();
    expect(c.getByText("0 de 1 vagas livres")).toBeInTheDocument();
  });

  it("sem o papel PARTICIPANT não há ação, e a situação aparece igual (FR-007)", async () => {
    const event = addEvent();
    addActivity(event, { title: "Oficina" });
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: organizerToken() });
    const c = within(await card("Oficina"));
    expect(await c.findByText("5 de 5 vagas livres")).toBeInTheDocument();
    expect(c.queryByRole("button")).not.toBeInTheDocument();
  });
});

describe("EventActivities — lista de espera (US3)", () => {
  it("gratuita lotada com fila oferece Entrar na lista de espera e mostra Na lista de espera", async () => {
    const event = addEvent();
    const a = addActivity(event, { title: "Minicurso", capacity: 1, waitlistEnabled: true });
    addRegistration(a, SEED.participant2);
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const c = within(await card("Minicurso"));
    expect(await c.findByText("Lotada — lista de espera aberta")).toBeInTheDocument();
    expect(c.queryByRole("button", { name: "Inscrever-se" })).not.toBeInTheDocument();
    await userEvent.click(c.getByRole("button", { name: "Entrar na lista de espera" }));
    expect(
      await screen.findByRole("alertdialog", { name: /lista de espera de “Minicurso”/ }),
    ).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Confirmar inscrição" }));
    expect(await c.findByText("Na lista de espera")).toBeInTheDocument();
    expect(db.registrations.find((r) => r.participantId === SEED.participant)?.status).toBe(
      "WAITLISTED",
    );
  });

  it("promovido aparece Confirmada ao recarregar a tela (FR-017)", async () => {
    const event = addEvent();
    const a = addActivity(event, { title: "Minicurso", capacity: 1, waitlistEnabled: true });
    addRegistration(a, SEED.participant, "WAITLISTED");
    const first = renderWithAuth(<EventActivities eventId={event.eventId} />, {
      token: participantToken(),
    });
    expect(
      await within(await card("Minicurso")).findByText("Na lista de espera"),
    ).toBeInTheDocument();
    first.unmount();

    // A promoção é regra do backend (S3); o dublê não a implementa, então o teste a simula.
    db.registrations.find((r) => r.participantId === SEED.participant)!.status = "CONFIRMED";
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    expect(await within(await card("Minicurso")).findByText("Confirmada")).toBeInTheDocument();
  });
});

describe("EventActivities — inscrição paga (S14 US1)", () => {
  afterEach(() => vi.useRealTimers());

  it("inscreve-se, vê Aguardando pagamento, Gerando cobrança e depois o link, sem recarregar", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    const event = addEvent();
    addActivity(event, { title: "Workshop", price: "25.00", capacity: 5 });
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });

    const workshop = within(await card("Workshop"));
    await user.click(await workshop.findByRole("button", { name: "Inscrever-se" }));
    await user.click(await screen.findByRole("button", { name: "Confirmar inscrição" }));

    expect(await workshop.findByText("Aguardando pagamento")).toBeInTheDocument();
    expect(await workshop.findByText("Gerando cobrança…")).toBeInTheDocument();
    expect(workshop.getByText(/^Pagar até /)).toBeInTheDocument();
    expect(await workshop.findByText("4 de 5 vagas livres")).toBeInTheDocument();

    await act(() => vi.advanceTimersByTimeAsync(3_500));
    const reg = db.registrations.find((r) => r.participantId === SEED.participant)!;
    expect(await workshop.findByRole("link", { name: "Pagar fatura" })).toHaveAttribute(
      "href",
      invoiceUrlOf(reg.id),
    );
  });
});

describe("EventActivities — confirmação pelo resultado (S14 US2)", () => {
  afterEach(() => vi.useRealTimers());
  const tick = (ms = 3_100) => act(() => vi.advanceTimersByTimeAsync(ms));

  it("aprovação vira Confirmada e Ver fatura sem recarregar", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const event = addEvent();
    const paid = addActivity(event, { title: "Workshop", price: "25.00" });
    const reg = addRegistration(paid, SEED.participant, "PENDING_PAYMENT");
    addPayment(reg, SEED.participant);
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const workshop = within(await card("Workshop"));
    await workshop.findByRole("link", { name: "Pagar fatura" });
    approvePayment(reg.id);
    await tick();
    expect(await workshop.findByText("Confirmada")).toBeInTheDocument();
    expect(await workshop.findByRole("link", { name: "Ver fatura" })).toBeInTheDocument();
  });

  it("expiração libera a vaga: a disponibilidade é recarregada e a atividade volta a oferecer a inscrição", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const event = addEvent();
    const paid = addActivity(event, { title: "Workshop", price: "25.00", capacity: 5 });
    const reg = addRegistration(paid, SEED.participant, "PENDING_PAYMENT");
    addPayment(reg, SEED.participant);
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const workshop = within(await card("Workshop"));
    expect(await workshop.findByText("4 de 5 vagas livres")).toBeInTheDocument();
    db.registrations.find((r) => r.id === reg.id)!.status = "EXPIRED";
    await tick();
    expect(await workshop.findByText("5 de 5 vagas livres")).toBeInTheDocument();
    expect(workshop.queryByRole("link", { name: "Pagar fatura" })).not.toBeInTheDocument();
    expect(await workshop.findByRole("button", { name: "Inscrever-se" })).toBeInTheDocument();
  });

  it("promoção da fila aparece sem recarregar (WAITLISTED também é consultada)", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const event = addEvent();
    const queue = addActivity(event, { title: "Oficina", capacity: 1, waitlistEnabled: true });
    const reg = addRegistration(queue, SEED.participant, "WAITLISTED");
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const oficina = within(await card("Oficina"));
    expect(await oficina.findByText("Na lista de espera")).toBeInTheDocument();
    db.registrations.find((r) => r.id === reg.id)!.status = "CONFIRMED";
    await tick();
    expect(await oficina.findByText("Confirmada")).toBeInTheDocument();
  });
});

describe("EventActivities — cancelamento (S14 US3, FR-013, FR-015)", () => {
  it("cancelar libera a vaga e a atividade volta a oferecer Inscrever-se", async () => {
    const event = addEvent();
    const activity = addActivity(event, { title: "Oficina", capacity: 1 });
    addRegistration(activity, SEED.participant, "CONFIRMED");
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const oficina = within(await card("Oficina"));
    expect(await oficina.findByText("0 de 1 vagas livres")).toBeInTheDocument();
    await userEvent.click(await oficina.findByRole("button", { name: "Cancelar inscrição" }));
    const dialog = await screen.findByRole("alertdialog", { name: /Oficina/ });
    expect(dialog).toHaveTextContent("Sua vaga será liberada.");
    await userEvent.click(screen.getByRole("button", { name: "Confirmar cancelamento" }));
    expect(await oficina.findByText("1 de 1 vagas livres")).toBeInTheDocument();
    expect(await oficina.findByRole("button", { name: "Inscrever-se" })).toBeInTheDocument();
    expect(oficina.queryByRole("button", { name: "Cancelar inscrição" })).not.toBeInTheDocument();
  });

  it("sair da fila: Você sairá da lista de espera, e a atividade volta a oferecer a fila", async () => {
    const event = addEvent();
    const queue = addActivity(event, { title: "Com fila", capacity: 1, waitlistEnabled: true });
    addRegistration(queue, SEED.participant2, "CONFIRMED");
    addRegistration(queue, SEED.participant, "WAITLISTED");
    renderWithAuth(<EventActivities eventId={event.eventId} />, { token: participantToken() });
    const item = within(await card("Com fila"));
    await userEvent.click(await item.findByRole("button", { name: "Cancelar inscrição" }));
    expect(await screen.findByRole("alertdialog", { name: /Com fila/ })).toHaveTextContent(
      "Você sairá da lista de espera.",
    );
    await userEvent.click(screen.getByRole("button", { name: "Confirmar cancelamento" }));
    expect(
      await item.findByRole("button", { name: "Entrar na lista de espera" }),
    ).toBeInTheDocument();
  });
});
