import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import { RegisterDialog } from "@/components/RegisterDialog";
import { db } from "../../mocks/db";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { addActivity, addEvent, addRegistration } from "../fixtures";
import { organizerToken, participantToken, SEED } from "../helpers";

/** Registra as chaves enviadas e, nas primeiras `failures` tentativas, simula falha de rede. */
function spyRegistrations(failures = 0) {
  const keys: string[] = [];
  let n = 0;
  server.use(
    http.post("*/api/registrations", ({ request }) => {
      keys.push(request.headers.get("idempotency-key") ?? "");
      if (n++ < failures) return HttpResponse.error();
      // sem retorno: segue para o handler do dublê
    }),
  );
  return keys;
}

function setup(token = participantToken(), mode: "register" | "waitlist" = "register") {
  const activity = addActivity(addEvent(), { title: "Oficina de Git" });
  const onRegistered = vi.fn();
  const onRefused = vi.fn();
  const view = renderWithAuth(
    <RegisterDialog
      activityId={activity.activityId}
      title={activity.title}
      mode={mode}
      onRegistered={onRegistered}
      onRefused={onRefused}
    />,
    { token },
  );
  return { activity, onRegistered, onRefused, ...view };
}

const confirmButton = () => screen.findByRole("button", { name: "Confirmar inscrição" });

describe("RegisterDialog (US2, FR-008, FR-009, FR-011)", () => {
  it("abre a confirmação com o título e envia o pedido com Idempotency-Key", async () => {
    const keys = spyRegistrations();
    const { onRegistered, activity } = setup();
    await userEvent.click(screen.getByRole("button", { name: "Inscrever-se" }));
    expect(await screen.findByRole("alertdialog", { name: /Oficina de Git/ })).toBeInTheDocument();
    await userEvent.click(await confirmButton());
    await waitFor(() => expect(onRegistered).toHaveBeenCalledTimes(1));
    expect(onRegistered.mock.calls[0][0]).toMatchObject({
      activityId: activity.activityId,
      status: "CONFIRMED",
    });
    expect(keys).toHaveLength(1);
    expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/);
  });

  it("após falha de rede, a nova tentativa usa a mesma chave; nova intenção usa outra", async () => {
    const keys = spyRegistrations(1);
    const { onRegistered } = setup();
    await userEvent.click(screen.getByRole("button", { name: "Inscrever-se" }));
    await userEvent.click(await confirmButton());
    expect(
      await screen.findByText("Não foi possível concluir. Tente de novo."),
    ).toBeInTheDocument();
    await userEvent.click(await confirmButton());
    await waitFor(() => expect(onRegistered).toHaveBeenCalledTimes(1));
    expect(keys).toHaveLength(2);
    expect(keys[1]).toBe(keys[0]);

    // nova intenção na mesma atividade (inscrição apagada no dublê) -> outra chave
    db.registrations.length = 0;
    await userEvent.click(screen.getByRole("button", { name: "Inscrever-se" }));
    await userEvent.click(await confirmButton());
    await waitFor(() => expect(keys).toHaveLength(3));
    expect(keys[2]).not.toBe(keys[0]);
  });

  it("SC-003: 20 cliques e retentativas após falhas resultam em exatamente uma inscrição", async () => {
    const keys = spyRegistrations(3);
    const { activity, onRegistered } = setup();
    await userEvent.click(screen.getByRole("button", { name: "Inscrever-se" }));
    for (let i = 0; i < 20; i++) {
      const button = screen.queryByRole("button", { name: "Confirmar inscrição" });
      if (!button) break;
      const before = keys.length;
      await userEvent.dblClick(button); // clique repetido enquanto o pedido está em andamento
      await waitFor(() => expect(keys.length).toBeGreaterThan(before));
      await waitFor(() => expect(button).toBeEnabled());
    }
    await waitFor(() => expect(onRegistered).toHaveBeenCalledTimes(1));
    expect(db.registrations.filter((r) => r.activityId === activity.activityId)).toHaveLength(1);
    expect(new Set(keys).size).toBe(1);
    expect(keys).toHaveLength(4); // 3 falhas + 1 sucesso, nenhum pedido duplicado em voo
  });

  it("409 activity-full fecha a confirmação e entrega a mensagem para o card recarregar", async () => {
    const { activity, onRefused, onRegistered } = setup();
    activity.capacity = 1;
    addRegistration(activity, SEED.participant2);
    await userEvent.click(screen.getByRole("button", { name: "Inscrever-se" }));
    await userEvent.click(await confirmButton());
    await waitFor(() => expect(onRefused).toHaveBeenCalledWith("Esta atividade lotou."));
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
    expect(onRegistered).not.toHaveBeenCalled();
  });

  it("403 do backend vira a mensagem de acesso negado", async () => {
    const { onRefused } = setup(organizerToken());
    await userEvent.click(screen.getByRole("button", { name: "Inscrever-se" }));
    await userEvent.click(await confirmButton());
    await waitFor(() =>
      expect(onRefused).toHaveBeenCalledWith(
        "Acesso negado: você não tem permissão para se inscrever.",
      ),
    );
  });

  it("modo lista de espera usa o rótulo próprio", async () => {
    setup(participantToken(), "waitlist");
    expect(screen.getByRole("button", { name: "Entrar na lista de espera" })).toBeInTheDocument();
  });
});

describe("RegisterDialog em atividade paga (S14 US1, FR-002, FR-003)", () => {
  const NOTICE =
    "A vaga fica reservada até o prazo de pagamento e só é confirmada após o pagamento aprovado.";

  function setupPaid(price: string) {
    const activity = addActivity(addEvent(), { title: "Workshop pago", price });
    const onRegistered = vi.fn();
    renderWithAuth(
      <RegisterDialog
        activityId={activity.activityId}
        title={activity.title}
        mode="register"
        price={price}
        onRegistered={onRegistered}
        onRefused={vi.fn()}
      />,
      { token: participantToken() },
    );
    return { onRegistered };
  }

  it("mostra o preço e o aviso de reserva, e entrega PENDING_PAYMENT", async () => {
    const keys = spyRegistrations();
    const { onRegistered } = setupPaid("25.00");
    await userEvent.click(screen.getByRole("button", { name: "Inscrever-se" }));
    const dialog = await screen.findByRole("alertdialog", { name: /Workshop pago/ });
    expect(dialog).toHaveTextContent(/R\$\s25,00/);
    expect(dialog).toHaveTextContent(NOTICE);
    await userEvent.click(await confirmButton());
    await waitFor(() => expect(onRegistered).toHaveBeenCalledTimes(1));
    expect(onRegistered.mock.calls[0][0]).toMatchObject({
      status: "PENDING_PAYMENT",
      expiresAt: expect.any(String),
    });
    expect(keys).toHaveLength(1);
  });

  it("gratuita não mostra o aviso de reserva", async () => {
    setupPaid("0.00");
    await userEvent.click(screen.getByRole("button", { name: "Inscrever-se" }));
    const dialog = await screen.findByRole("alertdialog", { name: /Workshop pago/ });
    expect(dialog).not.toHaveTextContent(NOTICE);
  });
});
