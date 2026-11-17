// Consulta periódica das inscrições (S14 research R4): quais inscrições a mantêm ativa e quais
// mudaram de estado desde o ciclo anterior. Só reflete o backend; nada é decidido aqui (FR-022).
import type { Registration } from "@/api/types";

/** Estados que ainda vão mudar sem ação da pessoa: pagamento pendente e fila (FR-009). */
export const isTracked = (r: Registration) =>
  r.status === "PENDING_PAYMENT" || r.status === "WAITLISTED";

/** Inscrições novas ou cujo estado mudou entre duas leituras. */
export function changedStatus(previous: Registration[], latest: Registration[]): Registration[] {
  const before = new Map(previous.map((r) => [r.id, r.status]));
  return latest.filter((r) => before.get(r.id) !== r.status);
}

export const POLL_FAILURE_NOTICE = "Não foi possível atualizar; tentando de novo";
/** Falhas seguidas da consulta antes de avisar a pessoa (research R4). */
export const POLL_FAILURES_BEFORE_NOTICE = 3;
