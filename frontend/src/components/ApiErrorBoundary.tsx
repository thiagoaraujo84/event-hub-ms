"use client";

import { ForbiddenError, NetworkError, NotFoundError, UnauthorizedError } from "@/api/errors";
import { AccessDenied } from "./AccessDenied";
import { ErrorState } from "./ErrorState";
import { LoadingState } from "./LoadingState";

/**
 * Tratamento central dos erros da API nas telas do organizador (FR-007):
 * 403 -> acesso negado (inclusive se a pessoa saiu da organização durante a sessão);
 * 401 -> o useApi já levou ao login; 404 -> não encontrado; demais -> tentar de novo.
 */
export function ApiErrorView({
  error,
  onRetry,
  notFoundMessage = "Não encontrado.",
}: {
  error: unknown;
  onRetry?: () => void;
  notFoundMessage?: string;
}) {
  if (error instanceof ForbiddenError) return <AccessDenied />;
  if (error instanceof UnauthorizedError)
    return <LoadingState label="Sua sessão expirou. Redirecionando…" />;
  if (error instanceof NotFoundError)
    return <ErrorState title="Não encontrado" message={notFoundMessage} />;
  if (error instanceof NetworkError)
    return <ErrorState message="Não foi possível falar com o servidor." onRetry={onRetry} />;
  return <ErrorState onRetry={onRetry} />;
}
