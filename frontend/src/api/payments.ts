// Operação de Pagamentos usada pela UI (contracts/http/payments.openapi.yaml, S14 research R1).
// `route` só aceita caminho e método existentes no contrato gerado: fora dele não compila.
import type { paths } from "./payments.schema";
import type { ApiFetch, Method, Paths, Route } from "./api-fetch";
import type { Payment } from "./types";

const route = <P extends keyof paths, M extends Method>(method: M, path: Route<P, M>) => ({
  method,
  path: path as keyof Paths,
});

/** Usado pelo teste de contrato para conferir que cada chamada existe no OpenAPI (SC-005). */
export const PAYMENTS_ROUTES = {
  getRegistrationPayment: route("get", "/registrations/{registrationId}/payment"),
} as const;

const P = PAYMENTS_ROUTES;

export function createPaymentsApi(api: ApiFetch) {
  return {
    /** Prazo, estado da cobrança e link da fatura; 404 enquanto Pagamentos não souber da inscrição. */
    getRegistrationPayment: (registrationId: string) =>
      api<Payment>(P.getRegistrationPayment.method, P.getRegistrationPayment.path, {
        params: { registrationId },
      }),
  };
}

export type PaymentsApi = ReturnType<typeof createPaymentsApi>;
