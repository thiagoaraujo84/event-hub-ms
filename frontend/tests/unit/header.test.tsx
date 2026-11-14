import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { Header } from "@/components/Header";
import { renderWithAuth } from "../auth";
import { makeToken, organizerToken, participantToken } from "../helpers";

vi.mock("next/navigation", () => ({
  usePathname: () => "/",
  useSearchParams: () => new URLSearchParams(),
}));

describe("Header", () => {
  it("sem sessão mostra Entrar e inicia o login guardando a página atual", async () => {
    const { auth } = renderWithAuth(<Header />);
    expect(screen.queryByRole("button", { name: "Sair" })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Entrar" }));
    expect(auth.signinRedirect).toHaveBeenCalledWith({ state: { returnTo: "/" } });
  });

  it("com sessão mostra só o nome (ou e-mail) da própria pessoa e Sair", async () => {
    const { auth } = renderWithAuth(<Header />, {
      token: organizerToken(),
      profile: {
        name: "Otávio Organizador",
        email: "organizer@eventhub.local",
        cpfCnpj: "11144477735",
      },
    });
    expect(screen.getByText("Otávio Organizador")).toBeInTheDocument();
    expect(screen.queryByText(/11144477735/)).not.toBeInTheDocument();
    expect(screen.queryByText(/organizer@eventhub.local/)).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Sair" }));
    expect(auth.signoutRedirect).toHaveBeenCalled();
  });

  it("sem nome no perfil, mostra o e-mail", () => {
    renderWithAuth(<Header />, {
      token: organizerToken(),
      profile: { email: "organizer@eventhub.local" },
    });
    expect(screen.getByText("organizer@eventhub.local")).toBeInTheDocument();
  });

  it.each([
    ["PARTICIPANT", true, participantToken()],
    ["PARTICIPANT e ORGANIZER", true, makeToken("x", ["PARTICIPANT", "ORGANIZER"])],
    ["só ORGANIZER", false, organizerToken()],
    ["ADMIN", false, makeToken("a", ["ADMIN"])],
  ])("S13: atalho Minhas inscrições com %s -> visível %s (FR-014)", (_, visible, token) => {
    renderWithAuth(<Header />, { token });
    const link = screen.queryByRole("link", { name: "Minhas inscrições" });
    if (visible) expect(link).toHaveAttribute("href", "/registrations");
    else expect(link).not.toBeInTheDocument();
  });
});
