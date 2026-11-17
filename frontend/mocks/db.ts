// Estado em memória do dublê do Núcleo, de Inscrições e de Pagamentos (S12 research R6,
// S13 research R12, S14 research R8).
// O seed usa os mesmos ids do realm (R10), para que o organizador de seed tenha uma organização.
import type {
  Activity,
  Event,
  Organization,
  PaymentStatus,
  RegistrationStatus,
} from "../src/api/types";

export const SEED_IDS = {
  participant: "00000000-0000-4000-8000-000000000001",
  participant2: "00000000-0000-4000-8000-000000000005",
  organizer: "00000000-0000-4000-8000-000000000002",
  organization: "10000000-0000-4000-8000-000000000001",
  otherOrganization: "10000000-0000-4000-8000-000000000002",
} as const;

/** Inscrição no dublê: o participante e a chave de idempotência não saem na API. */
export interface StoredRegistration {
  id: string;
  activityId: string;
  participantId: string;
  status: RegistrationStatus;
  createdAt: string;
  expiresAt?: string;
  idempotencyKey: string;
}

/**
 * Pagamento no dublê. Enquanto `status` for PENDING_CREATION, a fase de criação é derivada do relógio:
 * 404 até `readyAt - 1000`, PENDING_CREATION até `readyAt`, depois CHARGE_CREATED com o link.
 */
export interface StoredPayment {
  registrationId: string;
  participantId: string;
  status: PaymentStatus;
  amount: string;
  expiresAt: string;
  readyAt: number;
}

interface Db {
  organizations: Organization[];
  members: { organizationId: string; userId: string }[];
  events: Event[];
  activities: Activity[];
  registrations: StoredRegistration[];
  payments: StoredPayment[];
}

// Vazio de eventos e inscrições: os testes criam os próprios dados (S13, análise I1).
function seed(): Db {
  return {
    organizations: [
      { organizationId: SEED_IDS.organization, name: "Organização Demo" },
      { organizationId: SEED_IDS.otherOrganization, name: "Outra Organização" },
    ],
    members: [{ organizationId: SEED_IDS.organization, userId: SEED_IDS.organizer }],
    events: [],
    activities: [],
    registrations: [],
    payments: [],
  };
}

export let db: Db = seed();

export function resetDb() {
  db = seed();
}

export const isMember = (organizationId: string, userId: string) =>
  db.members.some((m) => m.organizationId === organizationId && m.userId === userId);

const at = (offsetHours: number) =>
  new Date(Date.now() + offsetHours * 3_600_000).toISOString().replace(/\.\d{3}Z$/, "Z");

/**
 * Programação de demonstração para o `next dev` com o dublê (só mocks/browser.ts):
 * um evento publicado com atividades gratuita, lotada, com fila, paga e paga lotada com fila.
 */
export function seedDemo() {
  const eventId = "20000000-0000-4000-8000-000000000001";
  db.events.push({
    eventId,
    organizationId: SEED_IDS.organization,
    title: "Semana de Tecnologia (demo)",
    description: "Programação de demonstração do dublê.",
    startsAt: at(48),
    endsAt: at(96),
    status: "PUBLISHED",
    publishedAt: at(-1),
  });
  const activity = (
    n: number,
    title: string,
    price: string,
    capacity: number,
    waitlist: boolean,
  ) => {
    const activityId = `30000000-0000-4000-8000-00000000000${n}`;
    db.activities.push({
      activityId,
      eventId,
      organizationId: SEED_IDS.organization,
      title,
      startsAt: at(50 + n),
      endsAt: at(51 + n),
      price,
      capacity,
      registrationOpensAt: at(-24),
      registrationClosesAt: at(49),
      waitlistEnabled: waitlist,
      status: "PUBLISHED",
      publishedAt: at(-1),
    });
    return activityId;
  };
  activity(1, "Oficina de Git", "0.00", 30, false);
  const full = activity(2, "Palestra lotada", "0.00", 1, false);
  const queue = activity(3, "Minicurso com fila", "0.00", 1, true);
  activity(4, "Workshop pago", "25.00", 20, false);
  const paidQueue = activity(5, "Imersão paga com fila", "40.00", 1, true);
  for (const activityId of [full, queue, paidQueue])
    db.registrations.push({
      id: crypto.randomUUID(),
      activityId,
      participantId: SEED_IDS.participant2,
      status: "CONFIRMED",
      createdAt: at(-2),
      idempotencyKey: crypto.randomUUID(),
    });
}
