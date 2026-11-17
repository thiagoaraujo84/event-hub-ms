// Recusas do backend -> mensagem própria (S13 FR-011, SC-005, research R9) e se a
// intenção acabou (descarta a chave de idempotência, research R3).
import { describe, expect, it } from "vitest";
import { ForbiddenError, NetworkError, NotFoundError, ProblemError } from "@/api/errors";
import {
  cancellationErrorMessage,
  isCancellationRefusal,
  isDefinitive,
  registrationErrorMessage,
} from "@/lib/registration-errors";

const P = "https://eventhub.local/problems/";
const problem = (status: number, slug: string) =>
  new ProblemError(status, { type: P + slug, title: slug, status });

describe("registrationErrorMessage", () => {
  it.each([
    [problem(409, "activity-full"), "Esta atividade lotou."],
    [problem(409, "already-registered"), "Você já tem inscrição nesta atividade."],
    [problem(422, "registration-not-open"), "As inscrições ainda não abriram."],
    [problem(422, "registration-closed"), "As inscrições foram encerradas."],
    [
      new NotFoundError(404, { type: P + "not-found", title: "x", status: 404 }),
      "Esta atividade não está mais disponível.",
    ],
    [problem(422, "idempotency-key-reuse"), "Não foi possível concluir. Tente de novo."],
    [new ProblemError(503), "Não foi possível concluir. Tente de novo."],
    [new NetworkError(new Error("offline")), "Não foi possível concluir. Tente de novo."],
  ])("%s", (error, message) => {
    expect(registrationErrorMessage(error)).toBe(message);
  });

  it("403 vira acesso negado", () => {
    expect(registrationErrorMessage(new ForbiddenError(403))).toBe(
      "Acesso negado: você não tem permissão para se inscrever.",
    );
  });
});

describe("isDefinitive", () => {
  it("404, 409 e 422 encerram a intenção; rede e 5xx permitem tentar de novo com a mesma chave", () => {
    expect(isDefinitive(problem(409, "activity-full"))).toBe(true);
    expect(isDefinitive(problem(422, "registration-closed"))).toBe(true);
    expect(isDefinitive(new NotFoundError(404))).toBe(true);
    expect(isDefinitive(new ProblemError(503))).toBe(false);
    expect(isDefinitive(new NetworkError(new Error("x")))).toBe(false);
  });
});

// Recusas do cancelamento (S14 FR-014, FR-016, research R5).
describe("cancellationErrorMessage e isCancellationRefusal", () => {
  it.each([
    [problem(422, "cancellation-closed"), "A atividade já começou; não é mais possível cancelar."],
    [
      new NotFoundError(404, { type: P + "not-found", title: "x", status: 404 }),
      "Inscrição não encontrada.",
    ],
    [new ForbiddenError(403, { type: P + "forbidden", title: "x", status: 403 }), "Acesso negado"],
    [new ProblemError(503), "Não foi possível cancelar. Tente de novo."],
    [new NetworkError(new Error("offline")), "Não foi possível cancelar. Tente de novo."],
  ])("%s", (error, message) => {
    expect(cancellationErrorMessage(error)).toBe(message);
  });

  it("recusa definitiva: 422 cancellation-closed e 404; rede, 5xx e 403 não recarregam", () => {
    expect(isCancellationRefusal(problem(422, "cancellation-closed"))).toBe(true);
    expect(
      isCancellationRefusal(
        new NotFoundError(404, { type: P + "not-found", title: "x", status: 404 }),
      ),
    ).toBe(true);
    expect(isCancellationRefusal(new ProblemError(503))).toBe(false);
    expect(isCancellationRefusal(new NetworkError(new Error("x")))).toBe(false);
    expect(
      isCancellationRefusal(
        new ForbiddenError(403, { type: P + "forbidden", title: "x", status: 403 }),
      ),
    ).toBe(false);
  });
});
