import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import { EventForm } from "@/components/EventForm";
import { db, SEED_IDS } from "../../mocks/db";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { organizerToken } from "../helpers";

const KEY = "/organizer/events/new?organizationId=x";

function draft(values: Record<string, string>) {
  sessionStorage.setItem(`draft:${KEY}`, JSON.stringify(values));
}

function renderForm(onCreated = vi.fn()) {
  renderWithAuth(
    <EventForm organizationId={SEED_IDS.organization} draftKey={KEY} onCreated={onCreated} />,
    {
      token: organizerToken(),
    },
  );
  return onCreated;
}

const VALID = {
  title: "Semana de TI",
  description: "Aberta ao público",
  startsAt: "2026-12-01T09:00:00-03:00",
  endsAt: "2026-12-03T18:00:00-03:00",
};

describe("EventForm", () => {
  it("campos obrigatórios vazios não enviam nada", async () => {
    const spy = vi.fn();
    server.use(http.post("*/api/organizations/:id/events", () => (spy(), HttpResponse.json({}))));
    renderForm();
    await userEvent.click(screen.getByRole("button", { name: "Salvar" }));
    expect(screen.getByRole("textbox", { name: /Título/ })).toHaveAttribute("aria-invalid", "true");
    expect(spy).not.toHaveBeenCalled();
  });

  it("término antes do início: erro no campo Término, sem requisição", async () => {
    const spy = vi.fn();
    server.use(http.post("*/api/organizations/:id/events", () => (spy(), HttpResponse.json({}))));
    draft({ ...VALID, endsAt: "2026-11-30T09:00:00-03:00" });
    renderForm();
    await userEvent.click(screen.getByRole("button", { name: "Salvar" }));
    expect(await screen.findByText("O término deve ser posterior ao início.")).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it("título acima de 200 caracteres é recusado localmente", async () => {
    draft({ ...VALID, title: "x".repeat(201) });
    renderForm();
    await userEvent.click(screen.getByRole("button", { name: "Salvar" }));
    expect(await screen.findByText("Use no máximo 200 caracteres.")).toBeInTheDocument();
    expect(db.events).toHaveLength(0);
  });

  it("erro 400 do servidor aparece junto ao campo certo (FR-016)", async () => {
    server.use(
      http.post("*/api/organizations/:id/events", () =>
        HttpResponse.json(
          {
            type: "https://eventhub.local/problems/validation",
            title: "Dados inválidos",
            status: 400,
            errors: [{ field: "endsAt", message: "O evento não pode durar mais de 30 dias." }],
          },
          { status: 400, headers: { "content-type": "application/problem+json" } },
        ),
      ),
    );
    draft(VALID);
    renderForm();
    await userEvent.click(screen.getByRole("button", { name: "Salvar" }));
    const message = await screen.findByText("O evento não pode durar mais de 30 dias.");
    expect(message.closest("[data-field='endsAt']")).not.toBeNull();
  });

  it("Salvar fica desabilitado durante o envio (duplo clique)", async () => {
    let release!: () => void;
    let calls = 0;
    server.use(
      http.post("*/api/organizations/:id/events", async () => {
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

  it("201 chama onCreated com o evento e apaga o rascunho", async () => {
    draft(VALID);
    const onCreated = renderForm();
    await userEvent.click(screen.getByRole("button", { name: "Salvar" }));
    await waitFor(() => expect(onCreated).toHaveBeenCalled());
    expect(onCreated.mock.calls[0][0]).toMatchObject({ title: "Semana de TI", status: "DRAFT" });
    expect(sessionStorage.getItem(`draft:${KEY}`)).toBeNull();
  });

  it("rascunho: desmontar e montar de novo restaura os valores digitados", async () => {
    const first = renderWithAuth(
      <EventForm organizationId={SEED_IDS.organization} draftKey={KEY} onCreated={vi.fn()} />,
      { token: organizerToken() },
    );
    await userEvent.type(screen.getByRole("textbox", { name: /Título/ }), "Semana");
    await userEvent.type(screen.getByRole("textbox", { name: /Descrição pública/ }), "Texto");
    first.unmount();

    renderForm();
    expect(screen.getByRole("textbox", { name: /Título/ })).toHaveValue("Semana");
    expect(screen.getByRole("textbox", { name: /Descrição pública/ })).toHaveValue("Texto");
  });
});
