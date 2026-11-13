import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import type { Activity, Event } from "@/api/types";
import { ActivityList } from "@/components/ActivityList";
import { db, SEED_IDS } from "../../mocks/db";
import { renderWithAuth } from "../auth";
import { organizerToken } from "../helpers";

const event: Event = {
  eventId: "20000000-0000-4000-8000-000000000001",
  organizationId: SEED_IDS.organization,
  title: "Semana",
  description: "d",
  startsAt: "2026-12-01T08:00:00-03:00",
  endsAt: "2026-12-03T18:00:00-03:00",
  status: "DRAFT",
  publishedAt: null,
};

const activity = (title: string, price: string, waitlistEnabled: boolean): Activity => ({
  activityId: crypto.randomUUID(),
  eventId: event.eventId,
  organizationId: event.organizationId,
  title,
  startsAt: "2026-12-01T09:00:00-03:00",
  endsAt: "2026-12-01T12:00:00-03:00",
  price,
  capacity: 30,
  registrationOpensAt: "2026-11-01T09:00:00-03:00",
  registrationClosesAt: "2026-11-30T18:00:00-03:00",
  waitlistEnabled,
  status: "DRAFT",
  publishedAt: null,
});

describe("ActivityList", () => {
  it("mostra horário, preço, capacidade, janela, lista de espera e status", async () => {
    db.events.push({ ...event });
    db.activities.push(
      activity("Oficina gratuita", "0.00", false),
      activity("Minicurso pago", "25.50", true),
    );
    renderWithAuth(<ActivityList event={event} />, { token: organizerToken() });

    const free = (await screen.findByText("Oficina gratuita")).closest("[role=row]") as HTMLElement;
    expect(within(free).getByText("Gratuita")).toBeInTheDocument();
    expect(within(free).getByText("30")).toBeInTheDocument();
    expect(within(free).getByText("Não")).toBeInTheDocument();
    expect(within(free).getByText("Rascunho")).toBeInTheDocument();
    expect(within(free).getByText(/01\/11\/2026.*30\/11\/2026/)).toBeInTheDocument();

    const paid = screen.getByText("Minicurso pago").closest("[role=row]") as HTMLElement;
    expect(within(paid).getByText(/^R\$\s25,50$/)).toBeInTheDocument();
    expect(within(paid).getByText("Sim")).toBeInTheDocument();

    expect(screen.getByRole("link", { name: "Nova atividade" })).toHaveAttribute(
      "href",
      `/organizer/activities/new?eventId=${event.eventId}`,
    );
  });

  it("publicar atividade de evento em Rascunho mostra o 409 e mantém Rascunho (cenário 4.6)", async () => {
    db.events.push({ ...event });
    db.activities.push(activity("Oficina", "0.00", false));
    renderWithAuth(<ActivityList event={event} />, { token: organizerToken() });
    const row = (await screen.findByText("Oficina")).closest("[role=row]") as HTMLElement;
    await userEvent.click(within(row).getByRole("button", { name: "Publicar" }));
    await userEvent.click(await screen.findByRole("button", { name: "Confirmar publicação" }));
    expect(
      await screen.findByText("Publique o evento antes de publicar suas atividades."),
    ).toBeInTheDocument();
    expect(within(row).getByText("Rascunho")).toBeInTheDocument();
  });

  it("evento publicado: publicar a atividade a deixa Publicada", async () => {
    db.events.push({ ...event, status: "PUBLISHED" });
    db.activities.push(activity("Oficina", "0.00", false));
    renderWithAuth(<ActivityList event={{ ...event, status: "PUBLISHED" }} />, {
      token: organizerToken(),
    });
    const row = (await screen.findByText("Oficina")).closest("[role=row]") as HTMLElement;
    await userEvent.click(within(row).getByRole("button", { name: "Publicar" }));
    await userEvent.click(await screen.findByRole("button", { name: "Confirmar publicação" }));
    expect(await within(row).findByText("Publicado")).toBeInTheDocument();
  });
});
