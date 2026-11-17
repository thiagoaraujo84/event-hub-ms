// canCancel e cancelEffect (S14 research R5, data-model "Cancelamento"): só orientam; quem decide
// é Inscrições (FR-022).
import { describe, expect, it } from "vitest";
import type { Activity, Registration } from "@/api/types";
import { cancelEffect, canCancel } from "@/lib/cancellation";

const NOW = Date.parse("2027-03-01T12:00:00Z");
const at = (h: number) => new Date(NOW + h * 3_600_000).toISOString();
const reg = (status: Registration["status"]): Registration => ({
  id: "r1",
  activityId: "a1",
  status,
  createdAt: at(-1),
});
const activity = (startsAt: string) => ({ activityId: "a1", startsAt }) as Activity;

describe("canCancel", () => {
  it.each(["CONFIRMED", "PENDING_PAYMENT", "WAITLISTED"] as const)(
    "%s antes do início: sim",
    (status) => {
      expect(canCancel(reg(status), activity(at(1)), NOW)).toBe(true);
    },
  );

  it.each(["CANCELLED", "EXPIRED", "PAYMENT_REJECTED"] as const)("%s (terminal): não", (status) => {
    expect(canCancel(reg(status), activity(at(1)), NOW)).toBe(false);
  });

  it("no início ou depois: não (FR-011)", () => {
    expect(canCancel(reg("CONFIRMED"), activity(at(0)), NOW)).toBe(false);
    expect(canCancel(reg("CONFIRMED"), activity(at(-1)), NOW)).toBe(false);
  });

  it("atividade fora da programação: sim, o backend decide (FR-016, FR-022)", () => {
    expect(canCancel(reg("CONFIRMED"), undefined, NOW)).toBe(true);
  });
});

describe("cancelEffect", () => {
  it.each([
    ["WAITLISTED", false, "Você sairá da lista de espera."],
    ["WAITLISTED", true, "Você sairá da lista de espera."],
    ["CONFIRMED", false, "Sua vaga será liberada."],
    ["CONFIRMED", true, "Sua vaga será liberada. Não há estorno pelo sistema."],
    ["PENDING_PAYMENT", true, "Sua vaga será liberada e a fatura deixará de valer."],
  ] as const)("%s (paga: %s)", (status, paid, text) => {
    expect(cancelEffect(status, paid)).toBe(text);
  });
});
