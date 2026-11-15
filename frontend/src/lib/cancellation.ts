// Quando oferecer o cancelamento e que efeito anunciar (S14 research R5, data-model).
// Só orienta: Inscrições decide e recusa com 422 cancellation-closed depois do início (FR-022).
import type { Activity, Registration, RegistrationStatus } from "@/api/types";

const CANCELLABLE: RegistrationStatus[] = ["CONFIRMED", "PENDING_PAYMENT", "WAITLISTED"];

/** Atividade fora da programação (`undefined`): oferece, e o backend decide (FR-016). */
export function canCancel(
  registration: Registration,
  activity: Pick<Activity, "startsAt"> | undefined,
  now: number,
): boolean {
  return (
    CANCELLABLE.includes(registration.status) &&
    (activity === undefined || now < Date.parse(activity.startsAt))
  );
}

/** Texto do efeito na confirmação (FR-012; contracts/ui-routes.md §3). */
export function cancelEffect(status: RegistrationStatus, paid: boolean): string {
  if (status === "WAITLISTED") return "Você sairá da lista de espera.";
  if (status === "PENDING_PAYMENT") return "Sua vaga será liberada e a fatura deixará de valer.";
  return paid ? "Sua vaga será liberada. Não há estorno pelo sistema." : "Sua vaga será liberada.";
}
