import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import { ActivityForm } from "@/components/ActivityForm";
import { db, SEED_IDS } from "../../mocks/db";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { organizerToken } from "../helpers";

const EVENT_ID = "20000000-0000-4000-8000-000000000001";
const KEY = `/organizer/activities/new?eventId=${EVENT_ID}`;

const VALID = {
  title: "Oficina de testes",
  startsAt: "2026-12-01T09:00:00-03:00",
  endsAt: "2026-12-01T12:00:00-03:00",
  price: "0",
  capacity: 30,
  registrationOpensAt: "2026-11-01T09:00:00-03:00",
  registrationClosesAt: "2026-11-30T18:00:00-03:00",
  waitlistEnabled: false,
};

function seedEvent() {
  db.events.push({
    eventId: EVENT_ID,
    organizationId: SEED_IDS.organization,
    title: "Semana",
    description: "d",
    startsAt: "2026-12-01T08:00:00-03:00",
    endsAt: "2026-12-03T18:00:00-03:00",
    status: "DRAFT",
    publishedAt: null,
  });
}

function draft(values: Record<string, unknown>) {
  sessionStorage.setItem(`draft:${KEY}`, JSON.stringify(values));
}

function renderForm(onCreated = vi.fn()) {
  seedEvent();
  renderWithAuth(<ActivityForm eventId={EVENT_ID} draftKey={KEY} onCreated={onCreated} />, {
    token: organizerToken(),
  });
  return onCreated;
}

function capturePost() {
  const bodies: unknown[] = [];
  server.use(
    http.post("*/api/events/:id/activities", async ({ request }) => {
      bodies.push(await request.json());
      return HttpResponse.json({}, { status: 500 });
    }),
  );
  return bodies;
}

const submit = () => userEvent.click(screen.getByRole("button", { name: "Salvar" }));

describe("ActivityForm", () => {
  it.each([
    ["capacidade 0", { capacity: 0 }, "A capacidade deve ser no mínimo 1."],
    ["preço negativo", { price: "-1" }, "Informe um preço maior ou igual a zero."],
    ["preço inválido", { price: "abc" }, "Informe um preço maior ou igual a zero."],
    [
      "término antes do início",
      { endsAt: "2026-12-01T08:00:00-03:00" },
      "O término deve ser posterior ao início.",
    ],
    [
      "janela incoerente",
      { registrationClosesAt: "2026-10-01T09:00:00-03:00" },
      "O encerramento das inscrições deve ser posterior à abertura.",
    ],
    [
      "inscrições encerram depois do início",
      { registrationClosesAt: "2026-12-01T10:00:00-03:00" },
      "As inscrições devem encerrar até o início da atividade.",
    ],
  ])("%s: erro no campo e nada enviado", async (_, override, message) => {
    const bodies = capturePost();
    draft({ ...VALID, ...override });
    renderForm();
    await submit();
    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(bodies).toHaveLength(0);
  });

  it("título obrigatório", async () => {
    const bodies = capturePost();
    draft({ ...VALID, title: "" });
    renderForm();
    await submit();
    expect(screen.getByRole("textbox", { name: /Título/ })).toHaveAttribute("aria-invalid", "true");
    expect(bodies).toHaveLength(0);
  });

  it("envia preço com vírgula como string do contrato e lista de espera padrão false", async () => {
    const bodies = capturePost();
    draft({ ...VALID, price: "25,5" });
    renderForm();
    await submit();
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ ...VALID, price: "25.50" });
  });

  it("erro 400 do servidor aparece junto ao campo", async () => {
    server.use(
      http.post("*/api/events/:id/activities", () =>
        HttpResponse.json(
          {
            type: "https://eventhub.local/problems/validation",
            title: "Dados inválidos",
            status: 400,
            errors: [
              {
                field: "registrationClosesAt",
                message: "As inscrições devem encerrar até o início.",
              },
            ],
          },
          { status: 400, headers: { "content-type": "application/problem+json" } },
        ),
      ),
    );
    draft(VALID);
    renderForm();
    await submit();
    const msg = await screen.findByText("As inscrições devem encerrar até o início.");
    expect(msg.closest("[data-field='registrationClosesAt']")).not.toBeNull();
  });

  it("Salvar fica desabilitado durante o envio", async () => {
    let calls = 0;
    let release!: () => void;
    server.use(
      http.post("*/api/events/:id/activities", async () => {
        calls++;
        await new Promise<void>((r) => (release = r));
        return HttpResponse.json({}, { status: 500 });
      }),
    );
    draft(VALID);
    renderForm();
    const button = screen.getByRole("button", { name: "Salvar" });
    await userEvent.click(button);
    await waitFor(() => expect(button).toHaveAttribute("data-pending", "true"));
    await userEvent.click(button);
    expect(calls).toBe(1);
    release();
  });

  it("201 chama onCreated e apaga o rascunho", async () => {
    draft({ ...VALID, price: "25,50", waitlistEnabled: true });
    const onCreated = renderForm();
    await submit();
    await waitFor(() => expect(onCreated).toHaveBeenCalled());
    expect(onCreated.mock.calls[0][0]).toMatchObject({
      price: "25.50",
      waitlistEnabled: true,
      status: "DRAFT",
    });
    expect(sessionStorage.getItem(`draft:${KEY}`)).toBeNull();
  });

  it("rascunho: desmontar e montar de novo restaura preço com vírgula e lista de espera", async () => {
    seedEvent();
    const first = renderWithAuth(
      <ActivityForm eventId={EVENT_ID} draftKey={KEY} onCreated={vi.fn()} />,
      {
        token: organizerToken(),
      },
    );
    await userEvent.type(screen.getByRole("textbox", { name: /Título/ }), "Oficina");
    await userEvent.type(screen.getByRole("textbox", { name: /Preço/ }), "12,5");
    await userEvent.click(screen.getByRole("switch", { name: /Lista de espera/ }));
    first.unmount();

    renderWithAuth(<ActivityForm eventId={EVENT_ID} draftKey={KEY} onCreated={vi.fn()} />, {
      token: organizerToken(),
    });
    expect(screen.getByRole("textbox", { name: /Título/ })).toHaveValue("Oficina");
    expect(screen.getByRole("textbox", { name: /Preço/ })).toHaveValue("12,5");
    expect(screen.getByRole("switch", { name: /Lista de espera/ })).toBeChecked();
  });
});
