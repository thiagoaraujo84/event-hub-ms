// Operações do Núcleo usadas pela UI (contracts/http/core.openapi.yaml): as 8 da área do
// organizador (S12) e a consulta pública (S13).
// `route` só aceita caminho e método existentes no contrato gerado: fora dele não compila.
import type { paths } from "./core.schema";
import type { ApiFetch, Method, Paths, Route } from "./api-fetch";
import type { Activity, ActivityInput, Event, EventInput, Organization } from "./types";

const route = <P extends keyof paths, M extends Method>(method: M, path: Route<P, M>) => ({
  method,
  path: path as keyof Paths,
});

/** Usado pelo teste de contrato para conferir que cada chamada existe no OpenAPI (SC-003). */
export const CORE_ROUTES = {
  listMyOrganizations: route("get", "/me/organizations"),
  listOrganizationEvents: route("get", "/organizations/{organizationId}/events"),
  createEvent: route("post", "/organizations/{organizationId}/events"),
  getEvent: route("get", "/events/{eventId}"),
  publishEvent: route("post", "/events/{eventId}/publish"),
  listEventActivities: route("get", "/events/{eventId}/activities"),
  createActivity: route("post", "/events/{eventId}/activities"),
  publishActivity: route("post", "/activities/{activityId}/publish"),
  listPublishedEvents: route("get", "/events"),
  listPublishedActivities: route("get", "/activities"),
} as const;

const R = CORE_ROUTES;

export function createCoreApi(api: ApiFetch) {
  return {
    listMyOrganizations: () =>
      api<Organization[]>(R.listMyOrganizations.method, R.listMyOrganizations.path),
    listOrganizationEvents: (organizationId: string) =>
      api<Event[]>(R.listOrganizationEvents.method, R.listOrganizationEvents.path, {
        params: { organizationId },
      }),
    createEvent: (organizationId: string, body: EventInput) =>
      api<Event>(R.createEvent.method, R.createEvent.path, { params: { organizationId }, body }),
    getEvent: (eventId: string) =>
      api<Event>(R.getEvent.method, R.getEvent.path, { params: { eventId } }),
    publishEvent: (eventId: string) =>
      api<Event>(R.publishEvent.method, R.publishEvent.path, { params: { eventId } }),
    listEventActivities: (eventId: string) =>
      api<Activity[]>(R.listEventActivities.method, R.listEventActivities.path, {
        params: { eventId },
      }),
    createActivity: (eventId: string, body: ActivityInput) =>
      api<Activity>(R.createActivity.method, R.createActivity.path, { params: { eventId }, body }),
    publishActivity: (activityId: string) =>
      api<Activity>(R.publishActivity.method, R.publishActivity.path, { params: { activityId } }),
    listPublishedEvents: () =>
      api<Event[]>(R.listPublishedEvents.method, R.listPublishedEvents.path),
    listPublishedActivities: (eventId?: string) =>
      api<Activity[]>(R.listPublishedActivities.method, R.listPublishedActivities.path, {
        query: { eventId },
      }),
  };
}

export type CoreApi = ReturnType<typeof createCoreApi>;
