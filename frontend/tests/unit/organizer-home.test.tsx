import { screen } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import { OrganizerHome } from "@/components/OrganizerHome";
import { db, SEED_IDS } from "../../mocks/db";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { makeToken, organizerToken } from "../helpers";

const event = (title: string, status: "DRAFT" | "PUBLISHED") => ({
  eventId: crypto.randomUUID(),
  organizationId: SEED_IDS.organization,
  title,
  description: "d",
  startsAt: "2026-12-01T09:00:00-03:00",
  endsAt: "2026-12-03T18:00:00-03:00",
  status,
  publishedAt: status === "PUBLISHED" ? "2026-10-01T12:00:00Z" : null,
});

describe("OrganizerHome", () => {
  it("lista a Organização Demo e seus eventos com status", async () => {
    db.events.push(event("Semana de TI", "DRAFT"), event("Congresso", "PUBLISHED"));
    renderWithAuth(<OrganizerHome organizationId={null} onSelectOrganization={vi.fn()} />, {
      token: organizerToken(),
    });
    expect(await screen.findByText("Organização Demo")).toBeInTheDocument();
    expect(await screen.findByText("Semana de TI")).toBeInTheDocument();
    expect(screen.getByText("Congresso")).toBeInTheDocument();
    expect(screen.getByText("Rascunho")).toBeInTheDocument();
    expect(screen.getByText("Publicado")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Novo evento" })).toHaveAttribute(
      "href",
      `/organizer/events/new?organizationId=${SEED_IDS.organization}`,
    );
    expect(screen.getByRole("link", { name: "Semana de TI" }).getAttribute("href")).toMatch(
      /^\/organizer\/event\?id=/,
    );
  });

  it("sem organização: explica e não oferece Novo evento", async () => {
    renderWithAuth(<OrganizerHome organizationId={null} onSelectOrganization={vi.fn()} />, {
      token: makeToken("sem-org", ["ORGANIZER"]),
    });
    expect(
      await screen.findByText(
        "Você ainda não pertence a nenhuma organização. Peça a um administrador para vinculá-lo.",
      ),
    ).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "Novo evento" })).not.toBeInTheDocument();
  });

  it("erro 5xx mostra Tentar de novo, que recarrega", async () => {
    let fail = true;
    server.use(
      http.get("*/api/me/organizations", () =>
        fail ? new HttpResponse(null, { status: 503 }) : HttpResponse.json([]),
      ),
    );
    renderWithAuth(<OrganizerHome organizationId={null} onSelectOrganization={vi.fn()} />, {
      token: organizerToken(),
    });
    const retry = await screen.findByRole("button", { name: "Tentar de novo" });
    fail = false;
    retry.click();
    expect(await screen.findByText(/não pertence a nenhuma organização/)).toBeInTheDocument();
  });

  it("organizador de duas organizações escolhe qual ver", async () => {
    db.members.push({ organizationId: SEED_IDS.otherOrganization, userId: SEED_IDS.organizer });
    const onSelect = vi.fn();
    renderWithAuth(
      <OrganizerHome organizationId={SEED_IDS.otherOrganization} onSelectOrganization={onSelect} />,
      { token: organizerToken() },
    );
    expect(await screen.findByRole("heading", { name: "Outra Organização" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Novo evento" })).toHaveAttribute(
      "href",
      `/organizer/events/new?organizationId=${SEED_IDS.otherOrganization}`,
    );
  });
});
