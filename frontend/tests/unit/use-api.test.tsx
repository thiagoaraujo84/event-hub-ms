import { renderHook } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { AuthContext } from "react-oidc-context";
import type { ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { UnauthorizedError } from "@/api/errors";
import { useApi } from "@/api/use-api";
import { server } from "../../mocks/node";
import { fakeAuth } from "../auth";
import { organizerToken } from "../helpers";

function setup(auth: ReturnType<typeof fakeAuth>) {
  const wrapper = ({ children }: { children: ReactNode }) => (
    <AuthContext.Provider value={auth}>{children}</AuthContext.Provider>
  );
  return renderHook(() => useApi(), { wrapper }).result.current.core;
}

describe("useApi", () => {
  it("renova com signinSilent e usa o token novo nas chamadas seguintes", async () => {
    const seen: (string | null)[] = [];
    server.use(
      http.get("*/api/me/organizations", ({ request }) => {
        const auth = request.headers.get("authorization");
        seen.push(auth);
        return auth === "Bearer velho"
          ? new HttpResponse(null, { status: 401 })
          : HttpResponse.json([]);
      }),
    );
    const auth = fakeAuth({
      token: "velho",
      overrides: { signinSilent: vi.fn(async () => ({ access_token: "novo" }) as never) },
    });
    const api = setup(auth);
    await api.listMyOrganizations();
    await api.listMyOrganizations();
    expect(auth.signinSilent).toHaveBeenCalledTimes(1);
    expect(seen).toEqual(["Bearer velho", "Bearer novo", "Bearer novo"]);
  });

  it("se a renovação falhar, leva ao login guardando rota + query", async () => {
    server.use(http.get("*/api/me/organizations", () => new HttpResponse(null, { status: 401 })));
    const auth = fakeAuth({
      token: organizerToken(),
      overrides: {
        signinSilent: vi.fn(async () => {
          throw new Error("login_required");
        }),
      },
    });
    window.history.pushState({}, "", "/organizer/event?id=42");
    const api = setup(auth);
    await expect(api.listMyOrganizations()).rejects.toBeInstanceOf(UnauthorizedError);
    expect(auth.signinRedirect).toHaveBeenCalledWith({
      state: { returnTo: "/organizer/event?id=42" },
    });
  });
});
