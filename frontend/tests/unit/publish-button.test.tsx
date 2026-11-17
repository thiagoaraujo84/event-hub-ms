import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { ProblemError } from "@/api/errors";
import { PublishButton } from "@/components/PublishButton";
import type { Status } from "@/api/types";

function setup(onPublish: () => Promise<{ status: Status }>, status: Status = "DRAFT") {
  const onPublished = vi.fn();
  render(
    <PublishButton
      label="evento Semana"
      status={status}
      onPublish={onPublish}
      onPublished={onPublished}
    />,
  );
  return onPublished;
}

describe("PublishButton", () => {
  it("pede confirmação e publica", async () => {
    const onPublish = vi.fn(async () => ({ status: "PUBLISHED" as Status }));
    const onPublished = setup(onPublish);
    await userEvent.click(screen.getByRole("button", { name: "Publicar" }));
    expect(onPublish).not.toHaveBeenCalled();
    await userEvent.click(await screen.findByRole("button", { name: "Confirmar publicação" }));
    await waitFor(() => expect(onPublished).toHaveBeenCalledWith({ status: "PUBLISHED" }));
  });

  it("cancelar não publica", async () => {
    const onPublish = vi.fn(async () => ({ status: "PUBLISHED" as Status }));
    setup(onPublish);
    await userEvent.click(screen.getByRole("button", { name: "Publicar" }));
    await userEvent.click(await screen.findByRole("button", { name: "Cancelar" }));
    expect(onPublish).not.toHaveBeenCalled();
  });

  it("409 mostra o detail junto ao botão e não publica", async () => {
    const onPublish = vi.fn(async () => {
      throw new ProblemError(409, {
        type: "https://eventhub.local/problems/event-not-published",
        title: "Evento não publicado",
        status: 409,
        detail: "Publique o evento antes de publicar suas atividades.",
      });
    });
    const onPublished = setup(onPublish);
    await userEvent.click(screen.getByRole("button", { name: "Publicar" }));
    await userEvent.click(await screen.findByRole("button", { name: "Confirmar publicação" }));
    expect(
      await screen.findByText("Publique o evento antes de publicar suas atividades."),
    ).toBeInTheDocument();
    expect(onPublished).not.toHaveBeenCalled();
  });

  it("já publicado (200 idempotente) não mostra erro", async () => {
    const onPublish = vi.fn(async () => ({ status: "PUBLISHED" as Status }));
    const onPublished = setup(onPublish);
    await userEvent.click(screen.getByRole("button", { name: "Publicar" }));
    await userEvent.click(await screen.findByRole("button", { name: "Confirmar publicação" }));
    await waitFor(() => expect(onPublished).toHaveBeenCalled());
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("não aparece para quem já está publicado", () => {
    setup(vi.fn(), "PUBLISHED");
    expect(screen.queryByRole("button", { name: "Publicar" })).not.toBeInTheDocument();
  });
});
