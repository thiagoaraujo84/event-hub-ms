// Dublê do Núcleo para desenvolvimento e testes de componente (research R6).
// Segue contracts/http/core.openapi.yaml; o teste de contrato (tests/contract) garante isso.
// Não é aceite: o T33 de aceite roda contra o Núcleo real (constituição V).
import { http, HttpResponse } from "msw";
import type { Activity, ActivityInput, Event, EventInput, Status } from "../src/api/types";
import { db, isMember } from "./db";

const PROBLEM = "https://eventhub.local/problems/";

type FieldError = { field: string; message: string };

function problem(
  status: number,
  slug: string,
  title: string,
  detail?: string,
  errors?: FieldError[],
) {
  return HttpResponse.json(
    { type: PROBLEM + slug, title, status, ...(detail && { detail }), ...(errors && { errors }) },
    { status, headers: { "content-type": "application/problem+json" } },
  );
}

const unauthorized = () => problem(401, "unauthorized", "Não autenticado");
const forbidden = () => problem(403, "forbidden", "Sem permissão");
const notFound = () => problem(404, "not-found", "Não encontrado");

// Lê o payload sem verificar a assinatura: o dublê não é barreira de segurança.
function caller(request: Request): { sub: string; roles: string[] } | null {
  const auth = request.headers.get("authorization");
  if (!auth?.startsWith("Bearer ")) return null;
  try {
    const payload = auth.slice(7).split(".")[1];
    const json = JSON.parse(atob(payload.replace(/-/g, "+").replace(/_/g, "/")));
    if (typeof json.sub !== "string") return null;
    return { sub: json.sub, roles: json.realm_access?.roles ?? [] };
  } catch {
    return null;
  }
}

const canManage = (user: { sub: string; roles: string[] }, organizationId: string) =>
  user.roles.includes("ORGANIZER") && isMember(organizationId, user.sub);

const isInstant = (v: unknown) =>
  typeof v === "string" &&
  /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2})$/.test(v) &&
  !isNaN(Date.parse(v));

function text(errors: FieldError[], body: Record<string, unknown>, field: string, max: number) {
  const v = body[field];
  if (typeof v !== "string" || v.trim().length === 0)
    errors.push({ field, message: "Campo obrigatório." });
  else if (v.length > max) errors.push({ field, message: `Use no máximo ${max} caracteres.` });
}

function period(
  errors: FieldError[],
  body: Record<string, unknown>,
  start: string,
  end: string,
  message: string,
) {
  for (const f of [start, end])
    if (!isInstant(body[f])) errors.push({ field: f, message: "Data e hora inválidas." });
  if (
    isInstant(body[start]) &&
    isInstant(body[end]) &&
    Date.parse(body[end] as string) <= Date.parse(body[start] as string)
  )
    errors.push({ field: end, message });
}

function validateEvent(body: Record<string, unknown>): FieldError[] {
  const errors: FieldError[] = [];
  text(errors, body, "title", 200);
  text(errors, body, "description", 5000);
  period(errors, body, "startsAt", "endsAt", "O término deve ser posterior ao início.");
  return errors;
}

// Mesmas regras de domínio do Núcleo (S1, ActivityValidator): atividade dentro do período
// do evento e inscrições encerrando até o início da atividade.
function validateActivity(body: Record<string, unknown>, event: Event): FieldError[] {
  const errors: FieldError[] = [];
  text(errors, body, "title", 200);
  period(errors, body, "startsAt", "endsAt", "O término deve ser posterior ao início.");
  const at = (f: string) => (isInstant(body[f]) ? Date.parse(body[f] as string) : NaN);
  if (at("startsAt") < Date.parse(event.startsAt))
    errors.push({ field: "startsAt", message: "Não pode ser anterior ao início do evento." });
  if (at("endsAt") > at("startsAt") && at("endsAt") > Date.parse(event.endsAt))
    errors.push({ field: "endsAt", message: "Não pode ser posterior ao término do evento." });
  if (typeof body.price !== "string" || !/^\d{1,7}\.\d{2}$/.test(body.price))
    errors.push({ field: "price", message: "Informe um preço maior ou igual a zero." });
  if (!Number.isInteger(body.capacity) || (body.capacity as number) < 1)
    errors.push({ field: "capacity", message: "A capacidade deve ser no mínimo 1." });
  period(
    errors,
    body,
    "registrationOpensAt",
    "registrationClosesAt",
    "O encerramento das inscrições deve ser posterior à abertura.",
  );
  if (
    at("registrationClosesAt") > at("registrationOpensAt") &&
    at("registrationClosesAt") > at("startsAt")
  )
    errors.push({
      field: "registrationClosesAt",
      message: "As inscrições devem encerrar até o início da atividade.",
    });
  if (typeof body.waitlistEnabled !== "boolean")
    errors.push({ field: "waitlistEnabled", message: "Valor inválido." });
  return errors;
}

async function readBody(request: Request): Promise<Record<string, unknown>> {
  try {
    const b = await request.json();
    return b && typeof b === "object" ? b : {};
  } catch {
    return {};
  }
}

const byStart = <T extends { startsAt: string }>(a: T, b: T) =>
  Date.parse(a.startsAt) - Date.parse(b.startsAt);
const now = () => new Date().toISOString().replace(/\.\d{3}Z$/, "Z");

function visibleEvent(eventId: string, sub: string): Event | undefined {
  const event = db.events.find((e) => e.eventId === eventId);
  if (!event) return undefined;
  if (event.status === "DRAFT" && !isMember(event.organizationId, sub)) return undefined;
  return event;
}

function visibleActivities(event: Event, sub: string): Activity[] {
  const all = db.activities.filter((a) => a.eventId === event.eventId);
  if (isMember(event.organizationId, sub)) return all;
  return event.status === "PUBLISHED" ? all.filter((a) => a.status === "PUBLISHED") : [];
}

const API = "*/api";

export const handlers = [
  http.get(`${API}/me/organizations`, ({ request }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    return HttpResponse.json(db.organizations.filter((o) => isMember(o.organizationId, user.sub)));
  }),

  http.get(`${API}/organizations/:organizationId/events`, ({ request, params }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    const organizationId = params.organizationId as string;
    if (!db.organizations.some((o) => o.organizationId === organizationId)) return notFound();
    if (!isMember(organizationId, user.sub)) return forbidden();
    return HttpResponse.json(
      db.events.filter((e) => e.organizationId === organizationId).sort(byStart),
    );
  }),

  http.post(`${API}/organizations/:organizationId/events`, async ({ request, params }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    const organizationId = params.organizationId as string;
    if (!db.organizations.some((o) => o.organizationId === organizationId)) return notFound();
    if (!canManage(user, organizationId)) return forbidden();
    const body = await readBody(request);
    const errors = validateEvent(body);
    if (errors.length) return problem(400, "validation", "Dados inválidos", undefined, errors);
    const input = body as unknown as EventInput;
    const event: Event = {
      eventId: crypto.randomUUID(),
      organizationId,
      title: input.title,
      description: input.description,
      startsAt: input.startsAt,
      endsAt: input.endsAt,
      status: "DRAFT",
      publishedAt: null,
    };
    db.events.push(event);
    return HttpResponse.json(event, {
      status: 201,
      headers: { Location: `/api/events/${event.eventId}` },
    });
  }),

  http.get(`${API}/events/:eventId`, ({ request, params }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    const event = visibleEvent(params.eventId as string, user.sub);
    return event ? HttpResponse.json(event) : notFound();
  }),

  http.post(`${API}/events/:eventId/publish`, ({ request, params }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    const event = visibleEvent(params.eventId as string, user.sub);
    if (!event) return notFound();
    if (!canManage(user, event.organizationId)) return forbidden();
    if (event.status === "CANCELLED")
      return problem(
        409,
        "event-cancelled",
        "Evento cancelado",
        "Um evento cancelado não pode ser publicado.",
      );
    if (event.status === "DRAFT")
      Object.assign(event, { status: "PUBLISHED" as Status, publishedAt: now() });
    return HttpResponse.json(event);
  }),

  http.get(`${API}/events/:eventId/activities`, ({ request, params }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    const event = visibleEvent(params.eventId as string, user.sub);
    if (!event) return notFound();
    return HttpResponse.json(visibleActivities(event, user.sub).sort(byStart));
  }),

  http.post(`${API}/events/:eventId/activities`, async ({ request, params }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    const event = visibleEvent(params.eventId as string, user.sub);
    if (!event) return notFound();
    if (!canManage(user, event.organizationId)) return forbidden();
    if (event.status === "CANCELLED")
      return problem(
        409,
        "event-cancelled",
        "Evento cancelado",
        "Não é possível criar atividades em um evento cancelado.",
      );
    const body = await readBody(request);
    const errors = validateActivity(body, event);
    if (errors.length) return problem(400, "validation", "Dados inválidos", undefined, errors);
    const input = body as unknown as ActivityInput;
    const activity: Activity = {
      activityId: crypto.randomUUID(),
      eventId: event.eventId,
      organizationId: event.organizationId,
      title: input.title,
      startsAt: input.startsAt,
      endsAt: input.endsAt,
      price: input.price,
      capacity: input.capacity,
      registrationOpensAt: input.registrationOpensAt,
      registrationClosesAt: input.registrationClosesAt,
      waitlistEnabled: input.waitlistEnabled,
      status: "DRAFT",
      publishedAt: null,
    };
    db.activities.push(activity);
    return HttpResponse.json(activity, {
      status: 201,
      headers: { Location: `/api/activities/${activity.activityId}` },
    });
  }),

  http.get(`${API}/activities/:activityId`, ({ request, params }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    const activity = db.activities.find((a) => a.activityId === params.activityId);
    const event = activity && visibleEvent(activity.eventId, user.sub);
    if (!activity || !event || !visibleActivities(event, user.sub).includes(activity))
      return notFound();
    return HttpResponse.json(activity);
  }),

  http.post(`${API}/activities/:activityId/publish`, ({ request, params }) => {
    const user = caller(request);
    if (!user) return unauthorized();
    const activity = db.activities.find((a) => a.activityId === params.activityId);
    const event = activity && visibleEvent(activity.eventId, user.sub);
    if (!activity || !event) return notFound();
    if (!canManage(user, activity.organizationId)) return forbidden();
    if (activity.status === "CANCELLED")
      return problem(
        409,
        "activity-cancelled",
        "Atividade cancelada",
        "Uma atividade cancelada não pode ser publicada.",
      );
    if (activity.status === "DRAFT" && event.status !== "PUBLISHED")
      return problem(
        409,
        "event-not-published",
        "Evento não publicado",
        "Publique o evento antes de publicar suas atividades.",
      );
    if (activity.status === "DRAFT")
      Object.assign(activity, { status: "PUBLISHED" as Status, publishedAt: now() });
    return HttpResponse.json(activity);
  }),
];
