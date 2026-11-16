import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { Programme } from "@/components/Programme";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { addEvent, hours, iso } from "../fixtures";
import { participantToken } from "../helpers";

describe("Programme (US1, FR-001, FR-001a)", () => {
  it("lista os eventos publicados ativos em ordem de início, com link para a página do evento", async () => {
    const later = addEvent({
      title: "Congresso",
      startsAt: iso(hours(72)),
      endsAt: iso(hours(80)),
    });
    addEvent({ title: "Semana de TI", startsAt: iso(hours(24)), endsAt: iso(hours(30)) });
    addEvent({ title: "Rascunho", status: "DRAFT", publishedAt: null });
    renderWithAuth(<Programme />, { token: participantToken() });

    expect(await screen.findByRole("heading", { name: "Programação" })).toBeInTheDocument();
    const links = await screen.findAllByRole("link", { name: /Semana de TI|Congresso/ });
    expect(links.map((l) => l.textContent)).toEqual(["Semana de TI", "Congresso"]);
    expect(screen.getByRole("link", { name: "Congresso" })).toHaveAttribute(
      "href",
      `/event?id=${later.eventId}`,
    );
    expect(screen.queryByText("Rascunho")).not.toBeInTheDocument();
  });

  it("evento já terminado fica só em Encerradas, recolhida por padrão", async () => {
    addEvent({ title: "Ativo" });
    addEvent({ title: "Edição passada", startsAt: iso(-hours(48)), endsAt: iso(-hours(24)) });
    renderWithAuth(<Programme />, { token: participantToken() });

    const trigger = await screen.findByRole("button", { name: /Encerradas/ });
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    expect(screen.getByRole("link", { name: "Ativo" })).toBeVisible();
    expect(screen.queryByRole("link", { name: "Edição passada" })).not.toBeInTheDocument();

    await userEvent.click(trigger);
    const panel = document.getElementById(trigger.getAttribute("aria-controls")!)!;
    expect(within(panel).getByRole("link", { name: "Edição passada" })).toBeVisible();
  });

  it("sem eventos publicados: mensagem própria", async () => {
    renderWithAuth(<Programme />, { token: participantToken() });
    expect(await screen.findByText("Nenhum evento publicado no momento.")).toBeInTheDocument();
  });

  it("erro do Núcleo mostra Tentar de novo, que recarrega", async () => {
    let fail = true;
    server.use(
      http.get("*/api/events", () =>
        fail ? new HttpResponse(null, { status: 503 }) : HttpResponse.json([]),
      ),
    );
    renderWithAuth(<Programme />, { token: participantToken() });
    const retry = await screen.findByRole("button", { name: "Tentar de novo" });
    fail = false;
    await userEvent.click(retry);
    expect(await screen.findByText("Nenhum evento publicado no momento.")).toBeInTheDocument();
  });
});
