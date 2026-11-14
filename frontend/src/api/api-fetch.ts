import type { paths } from "./core.schema";
import type { paths as ReportPaths } from "./reports.schema";
import {
  ForbiddenError,
  NetworkError,
  NotFoundError,
  ProblemError,
  UnauthorizedError,
} from "./errors";
import type { Problem } from "./types";

export type Method = "get" | "post";

/** Só combinações de caminho e método que existem no contrato compilam. */
export type Route<P extends keyof paths, M extends Method> = paths[P][M] extends undefined
  ? never
  : P;

export interface ApiFetchOptions {
  getAccessToken: () => string | undefined;
  /** Renovação silenciosa da sessão; devolve o novo access token ou lança. */
  renew: () => Promise<string | undefined>;
}

export interface RequestOptions {
  params?: Record<string, string>;
  body?: unknown;
  query?: Record<string, string | number>;
}

export type ApiFetch = <T>(
  method: Method,
  path: keyof paths | keyof ReportPaths,
  options?: RequestOptions,
) => Promise<T>;

function buildUrl(
  path: string,
  params: Record<string, string> = {},
  query: Record<string, string | number> = {},
): string {
  const filled = path.replace(/\{(\w+)\}/g, (_, name: string) => {
    if (!(name in params)) throw new Error(`Parâmetro ausente: ${name}`);
    return encodeURIComponent(params[name]);
  });
  const url = new URL(`/api${filled}`, window.location.origin);
  for (const [key, value] of Object.entries(query)) url.searchParams.set(key, String(value));
  return url.toString();
}

async function readProblem(response: Response): Promise<Partial<Problem> | undefined> {
  if (!/json/.test(response.headers.get("content-type") ?? "")) return undefined;
  try {
    return await response.json();
  } catch {
    return undefined;
  }
}

async function toError(response: Response): Promise<ProblemError> {
  const problem = await readProblem(response);
  switch (response.status) {
    case 401:
      return new UnauthorizedError(401, problem);
    case 403:
      return new ForbiddenError(403, problem);
    case 404:
      return new NotFoundError(404, problem);
    default:
      return new ProblemError(response.status, problem);
  }
}

/**
 * Cliente da API pública (`/api/`, ADR-010). Envia só o Bearer da pessoa autenticada,
 * nunca cabeçalhos de identidade (FR-004). Em 401, renova a sessão uma vez e repete.
 */
export function createApiFetch({ getAccessToken, renew }: ApiFetchOptions): ApiFetch {
  async function send(url: string, method: Method, body: unknown, token: string | undefined) {
    const headers: Record<string, string> = { Accept: "application/json" };
    if (token) headers.Authorization = `Bearer ${token}`;
    if (body !== undefined) headers["Content-Type"] = "application/json";
    try {
      return await fetch(url, {
        method: method.toUpperCase(),
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch (cause) {
      throw new NetworkError(cause);
    }
  }

  return async function apiFetch<T>(
    method: Method,
    path: keyof paths | keyof ReportPaths,
    options: RequestOptions = {},
  ) {
    const url = buildUrl(path, options.params, options.query);
    let response = await send(url, method, options.body, getAccessToken());

    if (response.status === 401) {
      let token: string | undefined;
      try {
        token = await renew();
      } catch {
        token = undefined;
      }
      if (!token) throw await toError(response);
      response = await send(url, method, options.body, token);
    }

    if (!response.ok) throw await toError(response);
    if (response.status === 204) return undefined as T;
    return (await response.json()) as T;
  };
}
