// Contexto OIDC falso para testes de componente: a lógica de PKCE é da biblioteca
// (research R3) e é exercitada de verdade nos testes de ponta a ponta.
import { render } from "@testing-library/react";
import { AuthContext, type AuthContextProps } from "react-oidc-context";
import type { ReactElement } from "react";
import { vi } from "vitest";

export interface FakeAuthOptions {
  token?: string;
  profile?: Record<string, unknown>;
  overrides?: Partial<AuthContextProps>;
}

export function fakeAuth({
  token,
  profile = {},
  overrides = {},
}: FakeAuthOptions = {}): AuthContextProps {
  const user = token
    ? { access_token: token, id_token: "id", profile: { sub: "s", ...profile }, expired: false }
    : undefined;
  return {
    isAuthenticated: Boolean(token),
    isLoading: false,
    activeNavigator: undefined,
    user,
    error: undefined,
    settings: {},
    signinRedirect: vi.fn(async () => undefined),
    signinSilent: vi.fn(async () => null),
    signoutRedirect: vi.fn(async () => undefined),
    removeUser: vi.fn(async () => undefined),
    ...overrides,
  } as unknown as AuthContextProps;
}

export function renderWithAuth(ui: ReactElement, options: FakeAuthOptions = {}) {
  const auth = fakeAuth(options);
  const result = render(<AuthContext.Provider value={auth}>{ui}</AuthContext.Provider>);
  return { ...result, auth };
}
