import type { Problem } from "./types";

export type FieldErrors = Record<string, string>;

export class ApiError extends Error {}

/** Erro devolvido pela API no formato RFC 9457 (Problem Details). */
export class ProblemError extends ApiError {
  readonly status: number;
  readonly type: string;
  readonly detail?: string;
  readonly fieldErrors: FieldErrors;

  constructor(status: number, problem?: Partial<Problem>) {
    super(problem?.detail ?? problem?.title ?? `HTTP ${status}`);
    this.status = status;
    this.type = problem?.type ?? "about:blank";
    this.detail = problem?.detail;
    this.fieldErrors = Object.fromEntries((problem?.errors ?? []).map((e) => [e.field, e.message]));
  }
}

export class UnauthorizedError extends ProblemError {}
export class ForbiddenError extends ProblemError {}
export class NotFoundError extends ProblemError {}

export class NetworkError extends ApiError {
  constructor(cause: unknown) {
    super("Não foi possível falar com o servidor.", { cause });
  }
}
