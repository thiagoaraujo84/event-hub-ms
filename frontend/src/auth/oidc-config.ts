// Cliente público com Authorization Code + PKCE (ADR-004, ADR-010, research R3).
// Sem segredo: atrás do Nginx a autoridade é a mesma origem da aplicação.
import { WebStorageStateStore, type User } from "oidc-client-ts";
import type { AuthProviderProps } from "react-oidc-context";

export const RETURN_TO_KEY = "auth:returnTo";

export function oidcConfig(): AuthProviderProps {
  const origin = window.location.origin;
  return {
    authority: process.env.NEXT_PUBLIC_OIDC_AUTHORITY ?? `${origin}/auth/realms/eventhub`,
    client_id: "eventhub-web",
    redirect_uri: `${origin}/`,
    post_logout_redirect_uri: `${origin}/`,
    response_type: "code",
    scope: "openid profile email",
    automaticSilentRenew: true,
    userStore: new WebStorageStateStore({ store: window.sessionStorage }),
    onSigninCallback: (user: User | void) => {
      // O callback chega em `/`; o destino original vai no `state` (FR-005).
      const state = user?.state as { returnTo?: string } | undefined;
      try {
        sessionStorage.setItem(RETURN_TO_KEY, state?.returnTo ?? "/");
      } catch {
        // sem storage: fica na página inicial
      }
      window.history.replaceState({}, document.title, window.location.pathname);
    },
  };
}

/** Rota + query atuais, para voltar depois do login. */
export function currentLocation(): string {
  return window.location.pathname + window.location.search;
}
