import { act, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MyRegistrations } from "@/components/MyRegistrations";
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
import { participant2Token, participantToken, SEED } from "../helpers";

describe("MyRegistrations (US4, FR-014–FR-016)", () => {
  it("lista as próprias inscrições, da mais recente para a mais antiga, com atividade, evento, início e estado", async () => {
    const event = addEvent({ title: "Semana de TI" });
    const a = addActivity(event, { title: "Oficina" });
    const b = addActivity(event, { title: "Palestra" });
    addRegistration(a, SEED.participant, "CONFIRMED"); // mais antiga
    addRegistration(b, SEED.participant, "WAITLISTED"); // mais recente
    addRegistration(a, SEED.participant2, "CONFIRMED"); // de outra pessoa
    renderWithAuth(<MyRegistrations />, { token: participantToken() });

    expect(await screen.findByRole("heading", { name: "Minhas inscrições" })).toBeInTheDocument();
    const items = await screen.findAllByRole("listitem");
    expect(items).toHaveLength(2);
    expect(within(items[0]).getByText("Palestra")).toBeInTheDocument();
    expect(within(items[0]).getByText("Na lista de espera")).toBeInTheDocument();
    expect(within(items[1]).getByText("Oficina")).toBeInTheDocument();
    expect(within(items[1]).getByText("Confirmada")).toBeInTheDocument();
    expect(within(items[1]).getByText("Semana de TI")).toBeInTheDocument();
    expect(within(items[1]).getByRole("link", { name: "Oficina" })).toHaveAttribute(
      "href",
      `/event?id=${event.eventId}`,
    );
  });

  it("inscrição cuja atividade saiu da programação continua listada (FR-016)", async () => {
    const event = addEvent();
    const gone = addActivity(event, { title: "Cancelada pelo organizador", status: "CANCELLED" });
    addRegistration(gone, SEED.participant, "CANCELLED");
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = (await screen.findAllByRole("listitem"))[0];
    expect(within(item).getByText("Atividade não disponível")).toBeInTheDocument();
    expect(within(item).getByText("Cancelada")).toBeInTheDocument();
  });

  it("sem inscrições: mensagem e caminho para a programação", async () => {
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    expect(await screen.findByText("Você ainda não tem inscrições.")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Ver programação" })).toHaveAttribute("href", "/");
  });

  it("erro mostra Tentar de novo, que recarrega", async () => {
    let fail = true;
    server.use(
      http.get("*/api/registrations", () =>
        fail ? new HttpResponse(null, { status: 503 }) : HttpResponse.json([]),
      ),
    );
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const retry = await screen.findByRole("button", { name: "Tentar de novo" });
    fail = false;
    await userEvent.click(retry);
    expect(await screen.findByText("Você ainda não tem inscrições.")).toBeInTheDocument();
  });
});

describe("MyRegistrations — pagamento (S14 US1, FR-004 a FR-007)", () => {
  it("PENDING_PAYMENT mostra o prazo e o link da fatura", async () => {
    const paid = addActivity(addEvent(), { title: "Workshop", price: "25.00" });
    const reg = addRegistration(paid, SEED.participant, "PENDING_PAYMENT");
    addPayment(reg, SEED.participant);
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Workshop" }));
    expect(item.getByText("Aguardando pagamento")).toBeInTheDocument();
    expect(await item.findByRole("link", { name: "Pagar fatura" })).toHaveAttribute(
      "href",
      invoiceUrlOf(reg.id),
    );
    expect(item.getByText(/^Pagar até /)).toBeInTheDocument();
  });

  it("CONFIRMED paga com APPROVED mostra Ver fatura", async () => {
    const paid = addActivity(addEvent(), { title: "Workshop", price: "25.00" });
    const reg = addRegistration(paid, SEED.participant, "CONFIRMED");
    addPayment(reg, SEED.participant, "APPROVED");
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Workshop" }));
    expect(await item.findByRole("link", { name: "Ver fatura" })).toHaveAttribute(
      "href",
      invoiceUrlOf(reg.id),
    );
  });

  it("CONFIRMED gratuita não consulta Pagamentos", async () => {
    let calls = 0;
    server.use(
      http.get("*/api/registrations/:id/payment", () => {
        calls++;
      }),
    );
    const free = addActivity(addEvent(), { title: "Oficina" });
    addRegistration(free, SEED.participant, "CONFIRMED");
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    expect(
      await within(await screen.findByRole("article", { name: "Oficina" })).findByText(
        "Confirmada",
      ),
    ).toBeInTheDocument();
    expect(calls).toBe(0);
  });
});

describe("MyRegistrations — confirmação pelo resultado (S14 US2, FR-008 a FR-010)", () => {
  afterEach(() => vi.useRealTimers());
  const tick = (ms = 3_100) => act(() => vi.advanceTimersByTimeAsync(ms));

  function countListCalls() {
    const calls = { n: 0 };
    server.use(
      http.get("*/api/registrations", () => {
        calls.n++;
      }),
    );
    return calls;
  }

  it("aprovação no backend vira Confirmada e Ver fatura sem recarregar; abrir o link não muda nada", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    const paid = addActivity(addEvent(), { title: "Workshop", price: "25.00" });
    const reg = addRegistration(paid, SEED.participant, "PENDING_PAYMENT");
    addPayment(reg, SEED.participant);
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Workshop" }));
    const link = await item.findByRole("link", { name: "Pagar fatura" });

    await user.click(link);
    await tick();
    expect(item.getByText("Aguardando pagamento")).toBeInTheDocument();

    approvePayment(reg.id);
    await tick();
    expect(await item.findByText("Confirmada")).toBeInTheDocument();
    expect(await item.findByRole("link", { name: "Ver fatura" })).toBeInTheDocument();
    expect(item.queryByText(/^Pagar até /)).not.toBeInTheDocument();
  });

  it.each([
    ["EXPIRED", "Expirada"],
    ["PAYMENT_REJECTED", "Pagamento recusado"],
  ] as const)("desfecho %s aparece com o rótulo, sem link", async (status, label) => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const paid = addActivity(addEvent(), { title: "Workshop", price: "25.00" });
    const reg = addRegistration(paid, SEED.participant, "PENDING_PAYMENT");
    addPayment(reg, SEED.participant);
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Workshop" }));
    await item.findByRole("link", { name: "Pagar fatura" });

    db.registrations.find((r) => r.id === reg.id)!.status = status;
    db.payments.find((p) => p.registrationId === reg.id)!.status = "CANCELLED";
    await tick();
    expect(await item.findByText(label)).toBeInTheDocument();
    expect(item.queryByRole("link", { name: "Pagar fatura" })).not.toBeInTheDocument();
  });

  it("sem inscrição aguardando pagamento ou na fila, não consulta de novo", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const calls = countListCalls();
    addRegistration(addActivity(addEvent(), { title: "Oficina" }), SEED.participant, "CONFIRMED");
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    await screen.findByRole("article", { name: "Oficina" });
    await tick(10_000);
    expect(calls.n).toBe(1);
  });

  it("WAITLISTED também é consultada: a promoção aparece sem recarregar", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const activity = addActivity(addEvent(), {
      title: "Oficina",
      capacity: 1,
      waitlistEnabled: true,
    });
    const reg = addRegistration(activity, SEED.participant, "WAITLISTED");
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Oficina" }));
    expect(item.getByText("Na lista de espera")).toBeInTheDocument();
    db.registrations.find((r) => r.id === reg.id)!.status = "CONFIRMED";
    await tick();
    expect(await item.findByText("Confirmada")).toBeInTheDocument();
  });

  it("três falhas seguidas mantêm o estado e mostram o aviso", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const paid = addActivity(addEvent(), { title: "Workshop", price: "25.00" });
    const reg = addRegistration(paid, SEED.participant, "PENDING_PAYMENT");
    addPayment(reg, SEED.participant);
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Workshop" }));
    await item.findByRole("link", { name: "Pagar fatura" });
    server.use(http.get("*/api/registrations", () => HttpResponse.error()));
    await tick();
    await tick();
    expect(
      screen.queryByText("Não foi possível atualizar; tentando de novo"),
    ).not.toBeInTheDocument();
    await tick();
    expect(
      await screen.findByText("Não foi possível atualizar; tentando de novo"),
    ).toBeInTheDocument();
    expect(item.getByText("Aguardando pagamento")).toBeInTheDocument();
    expect(item.getByRole("link", { name: "Pagar fatura" })).toBeInTheDocument();
  });
});

describe("MyRegistrations — cancelamento (S14 US3, FR-011 a FR-015)", () => {
  const cancelButton = (item: ReturnType<typeof within>) =>
    item.queryByRole("button", { name: "Cancelar inscrição" });

  it("oferece cancelar só em CONFIRMED, PENDING_PAYMENT e WAITLISTED antes do início", async () => {
    const event = addEvent();
    const future = (title: string) => addActivity(event, { title });
    addRegistration(future("Confirmada futura"), SEED.participant, "CONFIRMED");
    addRegistration(future("Na fila"), SEED.participant, "WAITLISTED");
    addRegistration(future("Já cancelada"), SEED.participant, "CANCELLED");
    addRegistration(future("Expirada"), SEED.participant, "EXPIRED");
    const started = addActivity(event, {
      title: "Já começou",
      startsAt: iso(-hours(1)),
      endsAt: iso(hours(1)),
      registrationOpensAt: iso(-hours(48)),
      registrationClosesAt: iso(-hours(2)),
    });
    addRegistration(started, SEED.participant, "CONFIRMED");
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = async (name: string) => within(await screen.findByRole("article", { name }));
    expect(cancelButton(await item("Confirmada futura"))).toBeInTheDocument();
    expect(cancelButton(await item("Na fila"))).toBeInTheDocument();
    expect(cancelButton(await item("Já cancelada"))).not.toBeInTheDocument();
    expect(cancelButton(await item("Expirada"))).not.toBeInTheDocument();
    expect(cancelButton(await item("Já começou"))).not.toBeInTheDocument();
  });

  it("cancelar uma paga aguardando pagamento: Cancelada, sem link nem nova ação de cancelar", async () => {
    const paid = addActivity(addEvent(), { title: "Workshop", price: "25.00" });
    const reg = addRegistration(paid, SEED.participant, "PENDING_PAYMENT");
    addPayment(reg, SEED.participant);
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Workshop" }));
    await item.findByRole("link", { name: "Pagar fatura" });
    await userEvent.click(item.getByRole("button", { name: "Cancelar inscrição" }));
    const dialog = await screen.findByRole("alertdialog", { name: /Workshop/ });
    expect(dialog).toHaveTextContent("Sua vaga será liberada e a fatura deixará de valer.");
    await userEvent.click(screen.getByRole("button", { name: "Confirmar cancelamento" }));
    expect(await item.findByText("Cancelada")).toBeInTheDocument();
    expect(item.queryByRole("link", { name: "Pagar fatura" })).not.toBeInTheDocument();
    expect(cancelButton(item)).not.toBeInTheDocument();
  });

  it("repetir o cancelamento de uma inscrição já cancelada noutra aba mostra Cancelada, sem erro", async () => {
    const activity = addActivity(addEvent(), { title: "Oficina" });
    const reg = addRegistration(activity, SEED.participant, "CONFIRMED");
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Oficina" }));
    db.registrations.find((r) => r.id === reg.id)!.status = "CANCELLED"; // outra aba
    await userEvent.click(item.getByRole("button", { name: "Cancelar inscrição" }));
    await userEvent.click(await screen.findByRole("button", { name: "Confirmar cancelamento" }));
    expect(await item.findByText("Cancelada")).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });
});

describe("MyRegistrations — promoção da fila (S14 US4)", () => {
  afterEach(() => vi.useRealTimers());
  const tick = (ms = 3_100) => act(() => vi.advanceTimersByTimeAsync(ms));

  it("promovida em atividade paga: Aguardando pagamento com prazo e Pagar fatura, sem recarregar", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const paid = addActivity(addEvent(), {
      title: "Imersão",
      price: "40.00",
      capacity: 1,
      waitlistEnabled: true,
    });
    const held = addRegistration(paid, SEED.participant2, "PENDING_PAYMENT");
    addRegistration(paid, SEED.participant, "WAITLISTED");
    renderWithAuth(<MyRegistrations />, { token: participantToken() });
    const item = within(await screen.findByRole("article", { name: "Imersão" }));
    expect(item.getByText("Na lista de espera")).toBeInTheDocument();

    // o outro participante cancela (pelo dublê, que promove o primeiro da fila)
    const response = await fetch(`http://localhost/api/registrations/${held.id}/cancel`, {
      method: "POST",
      headers: { Authorization: `Bearer ${participant2Token()}` },
    });
    expect(response.status).toBe(200);

    await tick();
    expect(await item.findByText("Aguardando pagamento")).toBeInTheDocument();
    expect(await item.findByText(/^Pagar até /)).toBeInTheDocument();
    // a cobrança do dublê fica pronta em 2 s: no mesmo ciclo ou no seguinte, o link aparece
    await tick();
    expect(await item.findByRole("link", { name: "Pagar fatura" })).toBeInTheDocument();
  });
});
