// paymentView: o que mostrar sobre o pagamento de uma inscrição (S14 research R3, data-model).
// Só orienta; quem decide confirmação e expiração é o backend (FR-022).
import { describe, expect, it } from "vitest";
import type { Payment, Registration } from "@/api/types";
import { NetworkError, ProblemError } from "@/api/errors";
import { needsPayment, paymentView, type PaymentResult } from "@/lib/payment";

const NOW = Date.parse("2027-03-01T12:00:00Z");
const at = (min: number) => new Date(NOW + min * 60_000).toISOString();
const URL_ = "https://sandbox.asaas.com/i/abc";

const reg = (status: Registration["status"], o: Partial<Registration> = {}): Registration => ({
  id: "r1",
  activityId: "a1",
  status,
  createdAt: at(-5),
  ...(status === "PENDING_PAYMENT" && { expiresAt: at(10) }),
  ...o,
});
const ok = (status: Payment["status"], invoiceUrl?: string): PaymentResult => ({
  status: "ok",
  data: { registrationId: "r1", status, ...(invoiceUrl && { invoiceUrl }) },
});
const view = (r: Registration, result: PaymentResult, paid = true, now = NOW) =>
  paymentView(r, paid, result, now);

describe("paymentView", () => {
  describe("aguardando pagamento", () => {
    it.each<[string, PaymentResult]>([
      ["404 (Pagamentos ainda sem notícia)", { status: "notFound" }],
      ["PENDING_CREATION", ok("PENDING_CREATION")],
      ["FAILED sem link", ok("FAILED")],
      ["CANCELLED sem link", ok("CANCELLED")],
      ["não consultado", { status: "skipped" }],
    ])("creating: %s", (_, result) => {
      expect(view(reg("PENDING_PAYMENT"), result)).toEqual({ kind: "creating", expiresAt: at(10) });
    });

    it("payable: CHARGE_CREATED com invoiceUrl", () => {
      expect(view(reg("PENDING_PAYMENT"), ok("CHARGE_CREATED", URL_))).toEqual({
        kind: "payable",
        url: URL_,
        expiresAt: at(10),
      });
    });

    it.each<[string, PaymentResult]>([
      ["rede", { status: "error", error: new NetworkError(new Error("x")) }],
      ["5xx", { status: "error", error: new ProblemError(503, undefined) }],
    ])("unavailable: erro de %s em Pagamentos (FR-017)", (_, result) => {
      expect(view(reg("PENDING_PAYMENT"), result)).toEqual({
        kind: "unavailable",
        expiresAt: at(10),
      });
    });

    it.each<[string, PaymentResult]>([
      ["payable", ok("CHARGE_CREATED", URL_)],
      ["creating", { status: "notFound" }],
      ["unavailable", { status: "error", error: new Error("x") }],
    ])("overdue: prazo vencido vence %s, sem link", (_, result) => {
      expect(view(reg("PENDING_PAYMENT"), result, true, Date.parse(at(11)))).toEqual({
        kind: "overdue",
      });
    });
  });

  describe("forbidden (403, FR-016)", () => {
    it.each(["PENDING_PAYMENT", "CONFIRMED"] as const)("vence tudo em %s", (status) => {
      expect(view(reg(status), { status: "forbidden" })).toEqual({ kind: "forbidden" });
    });

    it("vence também o prazo vencido", () => {
      expect(
        view(reg("PENDING_PAYMENT"), { status: "forbidden" }, true, Date.parse(at(11))),
      ).toEqual({ kind: "forbidden" });
    });
  });

  describe("confirmada", () => {
    it("receipt: paga com APPROVED e invoiceUrl (FR-007)", () => {
      expect(view(reg("CONFIRMED"), ok("APPROVED", URL_))).toEqual({ kind: "receipt", url: URL_ });
    });

    it.each<[string, PaymentResult]>([
      ["APPROVED sem link", ok("APPROVED")],
      ["404", { status: "notFound" }],
      ["erro", { status: "error", error: new Error("x") }],
    ])("none: paga com %s, sem mensagem de erro", (_, result) => {
      expect(view(reg("CONFIRMED"), result)).toEqual({ kind: "none" });
    });

    it("none: gratuita", () => {
      expect(view(reg("CONFIRMED"), { status: "skipped" }, false)).toEqual({ kind: "none" });
    });
  });

  it.each(["WAITLISTED", "CANCELLED", "EXPIRED", "PAYMENT_REJECTED"] as const)(
    "none: %s",
    (status) => {
      expect(view(reg(status), ok("CHARGE_CREATED", URL_))).toEqual({ kind: "none" });
    },
  );
});

describe("needsPayment", () => {
  it("consulta Pagamentos só para PENDING_PAYMENT e CONFIRMED paga", () => {
    expect(needsPayment(reg("PENDING_PAYMENT"), true)).toBe(true);
    expect(needsPayment(reg("CONFIRMED"), true)).toBe(true);
    expect(needsPayment(reg("CONFIRMED"), false)).toBe(false);
    expect(needsPayment(reg("WAITLISTED"), true)).toBe(false);
    expect(needsPayment(reg("CANCELLED"), true)).toBe(false);
  });
});
