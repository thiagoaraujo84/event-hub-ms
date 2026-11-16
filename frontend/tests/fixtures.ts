// Dados da S13 gravados direto no estado do dublê, com datas relativas a agora
// (janelas abertas por padrão), para os testes não envelhecerem.
import type { Activity, Event, Registration } from "../src/api/types";
import { db } from "../mocks/db";
import { SEED } from "./helpers";

const HOUR = 3_600_000;
export const iso = (offsetMs: number) =>
  new Date(Date.now() + offsetMs).toISOString().replace(/\.\d{3}Z$/, "Z");
export const hours = (n: number) => n * HOUR;

export function addEvent(overrides: Partial<Event> = {}): Event {
  const event: Event = {
    eventId: crypto.randomUUID(),
    organizationId: SEED.organization,
    title: "Semana de TI",
    description: "Aberta ao público",
    startsAt: iso(hours(48)),
    endsAt: iso(hours(96)),
    status: "PUBLISHED",
    publishedAt: iso(-hours(1)),
    ...overrides,
  };
  db.events.push(event);
  return event;
}

export function addActivity(event: Event, overrides: Partial<Activity> = {}): Activity {
  const activity: Activity = {
    activityId: crypto.randomUUID(),
    eventId: event.eventId,
    organizationId: event.organizationId,
    title: "Oficina",
    startsAt: iso(hours(50)),
    endsAt: iso(hours(52)),
    price: "0.00",
    capacity: 5,
    registrationOpensAt: iso(-hours(24)),
    registrationClosesAt: iso(hours(49)),
    waitlistEnabled: false,
    status: "PUBLISHED",
    publishedAt: iso(-hours(1)),
    ...overrides,
  };
  db.activities.push(activity);
  return activity;
}

/** Inscrição gravada direto no dublê (por exemplo, para lotar uma atividade). */
export function addRegistration(
  activity: Activity,
  participantId: string,
  status: Registration["status"] = "CONFIRMED",
): Registration {
  const registration = {
    id: crypto.randomUUID(),
    activityId: activity.activityId,
    participantId,
    status,
    // a inserida por último é a mais recente (contrato: mais recente primeiro)
    createdAt: iso(-60_000 + db.registrations.length * 1000),
    idempotencyKey: crypto.randomUUID(),
  };
  db.registrations.push(registration);
  const { id, activityId, createdAt } = registration;
  return { id, activityId, status, createdAt };
}
