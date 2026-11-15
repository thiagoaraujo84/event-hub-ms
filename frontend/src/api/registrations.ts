// Operações de Inscrições usadas pela UI (contracts/http/registrations.openapi.yaml, S13 e S14).
// `route` só aceita caminho e método existentes no contrato gerado: fora dele não compila.
import type { paths } from "./registrations.schema";
import type { ApiFetch, Method, Paths, Route } from "./api-fetch";
import type { Availability, Registration, RegistrationRequest } from "./types";

const route = <P extends keyof paths, M extends Method>(method: M, path: Route<P, M>) => ({
  method,
  path: path as keyof Paths,
});

/** Usado pelo teste de contrato para conferir que cada chamada existe no OpenAPI (SC-004). */
export const REGISTRATIONS_ROUTES = {
  getActivityAvailability: route("get", "/activities/{activityId}/availability"),
  createRegistration: route("post", "/registrations"),
  listMyRegistrations: route("get", "/registrations"),
  cancelRegistration: route("post", "/registrations/{registrationId}/cancel"),
} as const;

const R = REGISTRATIONS_ROUTES;

export function createRegistrationsApi(api: ApiFetch) {
  return {
    getActivityAvailability: (activityId: string) =>
      api<Availability>(R.getActivityAvailability.method, R.getActivityAvailability.path, {
        params: { activityId },
      }),
    /** A mesma chave em novas tentativas do mesmo pedido devolve a mesma inscrição (R3). */
    createRegistration: (activityId: string, idempotencyKey: string) =>
      api<Registration>(R.createRegistration.method, R.createRegistration.path, {
        body: { activityId } satisfies RegistrationRequest,
        headers: { "Idempotency-Key": idempotencyKey },
      }),
    listMyRegistrations: () =>
      api<Registration[]>(R.listMyRegistrations.method, R.listMyRegistrations.path),
    /** Idempotente no backend (200 em inscrição já CANCELLED), sem chave (S14 research R5). */
    cancelRegistration: (registrationId: string) =>
      api<Registration>(R.cancelRegistration.method, R.cancelRegistration.path, {
        params: { registrationId },
      }),
  };
}

export type RegistrationsApi = ReturnType<typeof createRegistrationsApi>;
