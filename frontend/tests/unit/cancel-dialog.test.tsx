// CancelDialog (S14 US3, FR-011 a FR-014, FR-016; research R5).
import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import type { Registration } from "@/api/types";
import { CancelDialog } from "@/components/CancelDialog";
import { db } from "../../mocks/db";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { addActivity, addEvent, addRegistration, hours, iso } from "../fixtures";
import { participantToken, SEED } from "../helpers";

function spyCancel() {
  const calls = { n: 0 };
  server.use(
    http.post("*/api/registrations/:id/cancel", () => {
      calls.n++;
    }),
  );
  return calls;
}

function setup(
  registration: Registration,
  { paid = false, auth = {} }: { paid?: boolean; auth?: Parameters<typeof renderWithAuth>[1] } = {},
) {
  const onCancelled = vi.fn();
  const onRefusal = vi.fn();
  const view = renderWithAuth(
    <CancelDialog
      registration={registration}
      activityTitle="Oficina de Git"
      paid={paid}
      onCancelled={onCancelled}
      onRefusal={onRefusal}
    />,
    { token: participantToken(), ...auth },
  );
  return { onCancelled, onRefusal, ...view };
}

const open = async () => {
  await userEvent.click(screen.getByRole("button", { name: "Cancelar inscrição" }));
  return screen.findByRole("alertdialog", { name: /Oficina de Git/ });
};
const confirm = () => screen.getByRole("button", { name: "Confirmar cancelamento" });

describe("CancelDialog", () => {
  it("mostra o efeito, cancela e entrega a inscrição CANCELLED", async () => {
    const reg = addRegistration(addActivity(addEvent()), SEED.participant, "CONFIRMED");
    const { onCancelled } = setup(reg);
    const dialog = await open();
    expect(dialog).toHaveTextContent("Sua vaga será liberada.");
    expect(screen.getByRole("button", { name: "Voltar" })).toBeInTheDocument();
    await userEvent.click(confirm());
    await waitFor(() => expect(onCancelled).toHaveBeenCalledTimes(1));
    expect(onCancelled.mock.calls[0][0]).toMatchObject({ id: reg.id, status: "CANCELLED" });
    await waitFor(() => expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument());
  });

  it.each([
    ["WAITLISTED", false, "Você sairá da lista de espera."],
    ["PENDING_PAYMENT", true, "Sua vaga será liberada e a fatura deixará de valer."],
    ["CONFIRMED", true, "Sua vaga será liberada. Não há estorno pelo sistema."],
  ] as const)("efeito em %s (paga: %s)", async (status, paid, text) => {
    const reg = addRegistration(addActivity(addEvent()), SEED.participant, status);
    setup(reg, { paid });
    expect(await open()).toHaveTextContent(text);
  });

  it("duplo clique gera um único pedido; o botão fica bloqueado durante o pedido", async () => {
    const calls = spyCancel();
    let release: () => void = () => {};
    server.use(
      http.post("*/api/registrations/:id/cancel", async () => {
        await new Promise<void>((r) => (release = r));
      }),
    );
    const reg = addRegistration(addActivity(addEvent()), SEED.participant, "CONFIRMED");
    const { onCancelled } = setup(reg);
    await open();
    const button = confirm();
    await userEvent.dblClick(button);
    await waitFor(() => expect(button).toBeDisabled());
    release();
    await waitFor(() => expect(onCancelled).toHaveBeenCalledTimes(1));
    expect(calls.n).toBe(1);
  });

  it("422 cancellation-closed: mensagem e onRefusal", async () => {
    const started = addActivity(addEvent(), {
      startsAt: iso(-hours(1)),
      endsAt: iso(hours(1)),
      registrationOpensAt: iso(-hours(48)),
      registrationClosesAt: iso(-hours(2)),
    });
    const reg = addRegistration(started, SEED.participant, "CONFIRMED");
    const { onRefusal, onCancelled } = setup(reg);
    await open();
    await userEvent.click(confirm());
    expect(
      await screen.findByText("A atividade já começou; não é mais possível cancelar."),
    ).toBeInTheDocument();
    expect(onRefusal).toHaveBeenCalledTimes(1);
    expect(onCancelled).not.toHaveBeenCalled();
  });

  it("404: Inscrição não encontrada e onRefusal", async () => {
    const reg = addRegistration(addActivity(addEvent()), SEED.participant2, "CONFIRMED");
    const { onRefusal } = setup(reg);
    await open();
    await userEvent.click(confirm());
    expect(await screen.findByText("Inscrição não encontrada.")).toBeInTheDocument();
    expect(onRefusal).toHaveBeenCalledTimes(1);
  });

  it("rede/5xx: mensagem e o diálogo continua aberto", async () => {
    server.use(http.post("*/api/registrations/:id/cancel", () => HttpResponse.error()));
    const reg = addRegistration(addActivity(addEvent()), SEED.participant, "CONFIRMED");
    const { onCancelled, onRefusal } = setup(reg);
    await open();
    await userEvent.click(confirm());
    expect(
      await screen.findByText("Não foi possível cancelar. Tente de novo."),
    ).toBeInTheDocument();
    expect(screen.getByRole("alertdialog")).toBeInTheDocument();
    expect(onCancelled).not.toHaveBeenCalled();
    expect(onRefusal).not.toHaveBeenCalled();
  });

  it("403: Acesso negado, sem dar o cancelamento como feito (FR-016)", async () => {
    server.use(
      http.post("*/api/registrations/:id/cancel", () =>
        HttpResponse.json(
          {
            type: "https://eventhub.local/problems/forbidden",
            title: "Sem permissão",
            status: 403,
          },
          { status: 403, headers: { "content-type": "application/problem+json" } },
        ),
      ),
    );
    const reg = addRegistration(addActivity(addEvent()), SEED.participant, "CONFIRMED");
    const { onCancelled } = setup(reg);
    await open();
    await userEvent.click(confirm());
    expect(await screen.findByText("Acesso negado")).toBeInTheDocument();
    expect(onCancelled).not.toHaveBeenCalled();
    expect(db.registrations.find((r) => r.id === reg.id)?.status).toBe("CONFIRMED");
  });

  it("401 com renovação que falha: leva ao login e não mostra Cancelada", async () => {
    server.use(
      http.post("*/api/registrations/:id/cancel", () =>
        HttpResponse.json(
          { type: "https://eventhub.local/problems/unauthorized", title: "x", status: 401 },
          { status: 401, headers: { "content-type": "application/problem+json" } },
        ),
      ),
    );
    const reg = addRegistration(addActivity(addEvent()), SEED.participant, "CONFIRMED");
    const { onCancelled, auth } = setup(reg);
    await open();
    await userEvent.click(confirm());
    await waitFor(() => expect(auth.signinRedirect).toHaveBeenCalled());
    expect(auth.signinSilent).toHaveBeenCalled();
    expect(onCancelled).not.toHaveBeenCalled();
    expect(screen.queryByText("Cancelada")).not.toBeInTheDocument();
  });

  it("Voltar fecha sem chamada", async () => {
    const calls = spyCancel();
    const reg = addRegistration(addActivity(addEvent()), SEED.participant, "CONFIRMED");
    setup(reg);
    await open();
    await userEvent.click(screen.getByRole("button", { name: "Voltar" }));
    await waitFor(() => expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument());
    expect(calls.n).toBe(0);
  });
});
