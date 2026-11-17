import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { MyRegistrations } from "@/components/MyRegistrations";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { addActivity, addEvent, addRegistration } from "../fixtures";
import { participantToken, SEED } from "../helpers";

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
