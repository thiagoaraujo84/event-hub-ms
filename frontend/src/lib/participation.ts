// Qual situação e qual ação mostrar para uma atividade (S13 research R4, data-model).
// Só orienta a pessoa: a reserva é decidida por Inscrições, e toda recusa é exibida (FR-023).
import type { Activity, Availability, Registration, RegistrationStatus } from "@/api/types";
import { isFree } from "./price";

export type AvailabilityState =
  | { status: "loading" }
  | { status: "ready"; data: Availability }
  | { status: "pending" }
  | { status: "error"; error: unknown };

export type ParticipationAction = "register" | "waitlist";

export type ParticipationView =
  | { kind: "ended" }
  | { kind: "registered"; status: RegistrationStatus }
  | { kind: "paid" }
  | { kind: "loading" }
  | { kind: "pending" }
  | { kind: "unavailable" }
  | { kind: "notOpen"; opensAt: string }
  | { kind: "closed" }
  | { kind: "register"; action?: "register" }
  | { kind: "waitlist"; action?: "waitlist" }
  | { kind: "full" };

const ACTIVE: RegistrationStatus[] = ["WAITLISTED", "PENDING_PAYMENT", "CONFIRMED"];

/** Inscrição ativa (RF05): a única que impede outra inscrição na mesma atividade. */
export const isActive = (status: RegistrationStatus) => ACTIVE.includes(status);

/** Vagas livres pela capacidade efetiva da disponibilidade (ADR-007). */
export const freeSeats = ({ capacity, reserved }: Pick<Availability, "capacity" | "reserved">) =>
  Math.max(0, capacity - reserved);

export function participationView(
  activity: Activity,
  availability: AvailabilityState,
  myRegistration: Registration | undefined,
  isParticipant: boolean,
  now: number,
): ParticipationView {
  if (Date.parse(activity.endsAt) < now) return { kind: "ended" };
  if (myRegistration && isActive(myRegistration.status))
    return { kind: "registered", status: myRegistration.status };
  if (!isFree(activity.price)) return { kind: "paid" };
  if (availability.status === "loading") return { kind: "loading" };
  if (availability.status === "pending") return { kind: "pending" };
  if (availability.status === "error") return { kind: "unavailable" };

  const { data } = availability;
  if (now < Date.parse(data.registrationOpensAt))
    return { kind: "notOpen", opensAt: data.registrationOpensAt };
  if (now >= Date.parse(data.registrationClosesAt)) return { kind: "closed" };
  if (freeSeats(data) > 0)
    return isParticipant ? { kind: "register", action: "register" } : { kind: "register" };
  if (activity.waitlistEnabled)
    return isParticipant ? { kind: "waitlist", action: "waitlist" } : { kind: "waitlist" };
  return { kind: "full" };
}
