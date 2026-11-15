// Recusas de Inscrições -> mensagem própria (S13 FR-011, research R9).
// Os textos fazem parte do contrato do T34 (contracts/ui-routes.md §3).
import { ForbiddenError, NotFoundError, ProblemError } from "@/api/errors";

const BY_TYPE: Record<string, string> = {
  "activity-full": "Esta atividade lotou.",
  "already-registered": "Você já tem inscrição nesta atividade.",
  "registration-not-open": "As inscrições ainda não abriram.",
  "registration-closed": "As inscrições foram encerradas.",
};

const GENERIC = "Não foi possível concluir. Tente de novo.";

const slug = (error: ProblemError) => error.type.split("/problems/")[1] ?? "";

export function registrationErrorMessage(error: unknown): string {
  if (error instanceof ForbiddenError)
    return "Acesso negado: você não tem permissão para se inscrever.";
  if (error instanceof NotFoundError) return "Esta atividade não está mais disponível.";
  if (error instanceof ProblemError) return BY_TYPE[slug(error)] ?? GENERIC;
  return GENERIC;
}

/**
 * Recusa definitiva: a intenção acabou e a chave de idempotência é descartada (research R3).
 * Falha de rede e 5xx não são definitivas: a nova tentativa reusa a mesma chave.
 */
export function isDefinitive(error: unknown): boolean {
  return error instanceof ProblemError && error.status >= 400 && error.status < 500;
}

// Recusas do cancelamento (S14 FR-014, FR-016, research R5). Textos do contrato do T35.
const CANCEL_GENERIC = "Não foi possível cancelar. Tente de novo.";

export function cancellationErrorMessage(error: unknown): string {
  if (error instanceof ForbiddenError) return "Acesso negado";
  if (error instanceof NotFoundError) return "Inscrição não encontrada.";
  if (error instanceof ProblemError && slug(error) === "cancellation-closed")
    return "A atividade já começou; não é mais possível cancelar.";
  return CANCEL_GENERIC;
}

/** Recusa definitiva do cancelamento: a tela recarrega o estado da inscrição (FR-014). */
export function isCancellationRefusal(error: unknown): boolean {
  return (
    error instanceof NotFoundError ||
    (error instanceof ProblemError && slug(error) === "cancellation-closed")
  );
}
