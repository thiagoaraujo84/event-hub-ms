"use client";

import { useLayoutEffect, useRef, useState } from "react";
import { useAuth, type AuthContextProps } from "react-oidc-context";
import { currentLocation } from "@/auth/oidc-config";
import { createApiFetch, type ApiFetch } from "./api-fetch";
import { createCoreApi, type CoreApi } from "./core";
import { createRegistrationsApi, type RegistrationsApi } from "./registrations";
import { createPaymentsApi, type PaymentsApi } from "./payments";
import { UnauthorizedError } from "./errors";
import { createReportsApi, type ReportsApi } from "./reports";

type AuthRef = { readonly current: AuthContextProps };

/** Clientes do Núcleo, de Inscrições, de Pagamentos e de Relatórios sobre a mesma sessão (S13 R2, S14 R1). */
export interface SessionApi {
  core: CoreApi;
  registrations: RegistrationsApi;
  payments: PaymentsApi;
  reports: ReportsApi;
}

/** Cliente estável: a sessão é lida da ref só quando uma chamada acontece, nunca no render. */
function createSessionApi(authRef: AuthRef): SessionApi {
  // Token renovado vale até o contexto refletir a nova sessão.
  const renewed: { from?: string; to?: string } = {};
  const fetcher = createApiFetch({
    getAccessToken: () => {
      const current = authRef.current.user?.access_token;
      return renewed.to && current === renewed.from ? renewed.to : current;
    },
    renew: async () => {
      const from = authRef.current.user?.access_token;
      const user = await authRef.current.signinSilent();
      renewed.from = from;
      renewed.to = user?.access_token ?? undefined;
      return renewed.to;
    },
  });
  const withLogin: ApiFetch = async (method, path, options) => {
    try {
      return await fetcher(method, path, options);
    } catch (error) {
      if (error instanceof UnauthorizedError)
        void authRef.current.signinRedirect({ state: { returnTo: currentLocation() } });
      throw error;
    }
  };
  return {
    core: createCoreApi(withLogin),
    registrations: createRegistrationsApi(withLogin),
    payments: createPaymentsApi(withLogin),
    reports: createReportsApi(withLogin),
  };
}

/**
 * APIs do Núcleo e de Inscrições ligadas à sessão: token atual, renovação silenciosa em 401 e,
 * se ela falhar, login de novo voltando à mesma rota (FR-005). Os formulários
 * não perdem dados porque o rascunho já está salvo (useFormDraft).
 */
export function useApi(): SessionApi {
  const auth = useAuth();
  const authRef = useRef(auth);
  useLayoutEffect(() => {
    authRef.current = auth;
  });
  // A ref só é lida dentro das chamadas assíncronas da API, depois do render.
  // eslint-disable-next-line react-hooks/refs
  const [api] = useState(() => createSessionApi(authRef));
  return api;
}
