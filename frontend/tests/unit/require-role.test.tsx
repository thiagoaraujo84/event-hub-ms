import { screen } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import { ForbiddenError } from "@/api/errors";
import { RequireAuth } from "@/auth/require-auth";
import { RequireRole } from "@/auth/require-role";
import { ApiErrorView } from "@/components/ApiErrorBoundary";
import { server } from "../../mocks/node";
import { renderWithAuth } from "../auth";
import { makeToken, organizerToken, participantToken } from "../helpers";

describe("RequireRole", () => {
  it("sem ORGANIZER mostra Acesso negado e não chama a API", async () => {
    const calls = vi.fn();
    server.use(
      http.all("*/api/*", () => {
        calls();
        return HttpResponse.json([]);
      }),
    );
    const child = vi.fn(() => <p>área</p>);
    const Child = () => child();
    renderWithAuth(
      <RequireRole role="ORGANIZER">
        <Child />
      </RequireRole>,
      { token: participantToken() },
    );
    expect(screen.getByRole("heading", { name: "Acesso negado" })).toBeInTheDocument();
    expect(screen.queryByText("área")).not.toBeInTheDocument();
    expect(child).not.toHaveBeenCalled();
    expect(calls).not.toHaveBeenCalled();
  });

  it("admin também não acessa", () => {
    renderWithAuth(
      <RequireRole role="ORGANIZER">
        <p>área</p>
      </RequireRole>,
      { token: makeToken("a", ["ADMIN"]) },
    );
    expect(screen.getByRole("heading", { name: "Acesso negado" })).toBeInTheDocument();
  });

  it("com ORGANIZER renderiza os filhos", () => {
    renderWithAuth(
      <RequireRole role="ORGANIZER">
        <p>área</p>
      </RequireRole>,
      { token: organizerToken() },
    );
    expect(screen.getByText("área")).toBeInTheDocument();
  });

  it("sem sessão não renderiza os filhos e inicia o login", () => {
    const { auth } = renderWithAuth(
      <RequireRole role="ORGANIZER">
        <p>área</p>
      </RequireRole>,
    );
    expect(screen.queryByText("área")).not.toBeInTheDocument();
    expect(auth.signinRedirect).toHaveBeenCalled();
  });
});

describe("ApiErrorView", () => {
  it("ForbiddenError vindo do backend mostra Acesso negado", () => {
    renderWithAuth(<ApiErrorView error={new ForbiddenError(403)} />, { token: organizerToken() });
    expect(screen.getByRole("heading", { name: "Acesso negado" })).toBeInTheDocument();
  });

  it("S13 US1.6: /event?id=… sem sessão leva ao login e volta ao mesmo evento", async () => {
    window.history.pushState({}, "", "/event?id=42");
    const { auth } = renderWithAuth(
      <RequireAuth>
        <p>evento</p>
      </RequireAuth>,
    );
    await vi.waitFor(() =>
      expect(auth.signinRedirect).toHaveBeenCalledWith({ state: { returnTo: "/event?id=42" } }),
    );
    expect(screen.queryByText("evento")).not.toBeInTheDocument();
  });

  it("S13: /registrations sem PARTICIPANT mostra Acesso negado e não chama a API", () => {
    const calls = vi.fn();
    server.use(
      http.all("*/api/*", () => {
        calls();
        return HttpResponse.json([]);
      }),
    );
    renderWithAuth(
      <RequireRole role="PARTICIPANT">
        <p>minhas</p>
      </RequireRole>,
      { token: organizerToken() },
    );
    expect(screen.getByRole("heading", { name: "Acesso negado" })).toBeInTheDocument();
    expect(screen.queryByText("minhas")).not.toBeInTheDocument();
    expect(calls).not.toHaveBeenCalled();
  });
});
