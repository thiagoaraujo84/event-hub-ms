"use client";

import { useEffect, useRef, type ReactNode } from "react";
import { useAuth } from "react-oidc-context";
import { ErrorState } from "@/components/ErrorState";
import { LoadingState } from "@/components/LoadingState";
import { currentLocation } from "./oidc-config";

/**
 * Exige sessão. Sem sessão, inicia o login e volta à mesma rota depois (FR-005).
 * Com sessão expirada, tenta renovar em silêncio antes de pedir login (cenário 1.5).
 */
export function RequireAuth({ children }: { children: ReactNode }) {
  const auth = useAuth();
  const started = useRef(false);

  useEffect(() => {
    if (
      auth.isLoading ||
      auth.isAuthenticated ||
      auth.activeNavigator ||
      auth.error ||
      started.current
    )
      return;
    started.current = true;
    const login = () => auth.signinRedirect({ state: { returnTo: currentLocation() } });
    if (auth.user?.expired) auth.signinSilent().catch(login);
    else login();
  }, [auth]);

  if (auth.error)
    return (
      <ErrorState
        title="Não foi possível entrar"
        message="O serviço de login não respondeu. Tente de novo em instantes."
        onRetry={() => auth.signinRedirect({ state: { returnTo: currentLocation() } })}
      />
    );
  if (!auth.isAuthenticated) return <LoadingState label="Verificando sua sessão…" />;
  return children;
}
