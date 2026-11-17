import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import Ajv2020 from "ajv/dist/2020";
import addFormats from "ajv-formats";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { parse } from "yaml";
import { EventReport } from "@/components/EventReport";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { organizerToken } from "../helpers";

const eventId = "20000000-0000-4000-8000-000000000001";
const report = {
  eventId,
  organizationId: "10000000-0000-4000-8000-000000000001",
  collectionStartedAt: "2026-11-14T12:00:00Z",
  lastUpdatedAt: "2026-11-14T12:10:00Z",
  generatedAt: "2026-11-14T12:11:00Z",
  coverage: {
    history: "OBSERVED_EVENTS",
    registrationFailures: false,
    paymentFailures: false,
    attendance: false,
  },
  registrations: {
    totalObserved: 5,
    byStatus: {
      WAITLISTED: 1,
      PENDING_PAYMENT: 1,
      CONFIRMED: 2,
      CANCELLED: 1,
      EXPIRED: null,
      PAYMENT_REJECTED: null,
    },
  },
  payments: { approved: 1, refused: null, expired: null, failed: null },
  checkedIn: null,
  activities: [
    {
      activityId: "30000000-0000-4000-8000-000000000001",
      declaredCapacity: 1,
      occupiedSeats: 2,
      waitlisted: 1,
      exceedsDeclaredCapacity: true,
    },
  ],
  page: { limit: 50, offset: 0, totalActivities: 51 },
};

function renderReport() {
  return renderWithAuth(<EventReport eventId={eventId} />, { token: organizerToken() });
}

describe("Relatório do evento", () => {
  it("usa uma resposta compatível com o contrato compartilhado", () => {
    const contract = parse(
      readFileSync(resolve(__dirname, "../../../contracts/http/reports.openapi.yaml"), "utf8"),
    ) as { components: Record<string, unknown> };
    const validator = new Ajv2020({ strict: false });
    addFormats(validator);
    const validate = validator.compile({
      $ref: "#/components/schemas/EventReport",
      components: contract.components,
    });
    expect(validate(report), JSON.stringify(validate.errors)).toBe(true);
  });
  it("apresenta cobertura parcial, métricas indisponíveis e ocupação excedida", async () => {
    server.use(http.get("*/api/reports/events/:id", () => HttpResponse.json(report)));
    renderReport();
    expect(await screen.findByRole("heading", { name: "Relatório do evento" })).toBeInTheDocument();
    expect(screen.getByText(/histórico anterior/)).toBeInTheDocument();
    expect(screen.getAllByText("Indisponível").length).toBeGreaterThan(0);
    expect(screen.getByText("Acima da capacidade declarada")).toBeInTheDocument();
  });

  it("pagina e atualiza preservando os parâmetros", async () => {
    const offsets: number[] = [];
    server.use(
      http.get("*/api/reports/events/:id", ({ request }) => {
        expect(request.headers.get("Authorization")).toMatch(/^Bearer /);
        expect(request.headers.get("X-User-Id")).toBeNull();
        const offset = Number(new URL(request.url).searchParams.get("offset"));
        offsets.push(offset);
        return HttpResponse.json({ ...report, page: { ...report.page, offset } });
      }),
    );
    renderReport();
    await userEvent.click(await screen.findByRole("button", { name: "Próxima página" }));
    await screen.findByText("Página 2 de 2");
    await userEvent.click(screen.getByRole("button", { name: "Atualizar" }));
    await screen.findByRole("heading", { name: "Relatório do evento" });
    expect(offsets).toEqual([0, 50, 50]);
  });

  it("permite tentar novamente após falha", async () => {
    let failed = true;
    server.use(
      http.get("*/api/reports/events/:id", () =>
        failed ? new HttpResponse(null, { status: 503 }) : HttpResponse.json(report),
      ),
    );
    renderReport();
    const retry = await screen.findByRole("button", { name: "Tentar de novo" });
    failed = false;
    await userEvent.click(retry);
    expect(await screen.findByRole("heading", { name: "Relatório do evento" })).toBeInTheDocument();
  });

  it("informa ausência de atividades observadas", async () => {
    server.use(
      http.get("*/api/reports/events/:id", () =>
        HttpResponse.json({
          ...report,
          activities: [],
          page: { ...report.page, totalActivities: 0 },
        }),
      ),
    );
    renderReport();
    expect(
      await screen.findByText("Nenhuma atividade observada nesta página."),
    ).toBeInTheDocument();
  });

  it("informa relatório ainda desconhecido sem repetir a consulta", async () => {
    server.use(http.get("*/api/reports/events/:id", () => new HttpResponse(null, { status: 404 })));
    renderReport();
    expect(
      await screen.findByText(/O evento e seu vínculo podem ainda estar sendo processados/),
    ).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Tentar de novo" })).not.toBeInTheDocument();
  });
});
