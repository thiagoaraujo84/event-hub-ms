// O dublê de Pagamentos segue contracts/http/payments.openapi.yaml (S14: FR-019, FR-020, SC-005).
// A correção de uma divergência é sempre no dublê; o contrato é da S4.
import { describe, expect, it, vi, afterEach } from "vitest";
import { PAYMENTS_ROUTES } from "@/api/payments";
import { db } from "../../mocks/db";
import { addActivity, addEvent } from "../fixtures";
import { organizerToken, participant2Token, participantToken } from "../helpers";
import { hasOperation, validateResponse } from "./validator";

const T = "/registrations/{registrationId}/payment";

async function payment(registrationId: string, token?: string) {
  const response = await fetch(`http://localhost/api/registrations/${registrationId}/payment`, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  const json = await response.json();
  validateResponse("GET", T, response.status, json, "payments");
  return { status: response.status, json };
}

async function registerPaid(token = participantToken()) {
  const activity = addActivity(addEvent(), { price: "25.00" });
  const response = await fetch("http://localhost/api/registrations", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${token}`,
      "Content-Type": "application/json",
      "Idempotency-Key": crypto.randomUUID(),
    },
    body: JSON.stringify({ activityId: activity.activityId }),
  });
  return (await response.json()) as { id: string; status: string };
}

afterEach(() => vi.useRealTimers());

describe("cliente usa só operações do contrato de Pagamentos", () => {
  it.each(Object.entries(PAYMENTS_ROUTES))("%s", (_, { method, path }) => {
    expect(hasOperation(method, path, "payments")).toBe(true);
  });
});

describe("dublê de Pagamentos x contrato", () => {
  it("getRegistrationPayment: 404 → PENDING_CREATION → CHARGE_CREATED com invoiceUrl", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    const registration = await registerPaid();
    expect(registration.status).toBe("PENDING_PAYMENT");
    expect((await payment(registration.id, participantToken())).status).toBe(404);

    vi.advanceTimersByTime(1_500);
    const creating = await payment(registration.id, participantToken());
    expect(creating.json).toMatchObject({ status: "PENDING_CREATION" });
    expect(creating.json.invoiceUrl).toBeUndefined();

    vi.advanceTimersByTime(1_000);
    const created = await payment(registration.id, participantToken());
    expect(created.json).toMatchObject({ status: "CHARGE_CREATED" });
    expect(created.json.invoiceUrl).toEqual(expect.stringMatching(/^https:\/\//));
  });

  it("getRegistrationPayment: APPROVED com invoiceUrl depois da aprovação", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    const registration = await registerPaid();
    vi.advanceTimersByTime(3_000);
    const { approvePayment } = await import("../../mocks/handlers");
    approvePayment(registration.id);
    const approved = await payment(registration.id, participantToken());
    expect(approved.json).toMatchObject({ status: "APPROVED" });
    expect(approved.json.invoiceUrl).toEqual(expect.any(String));
    expect(db.registrations.find((r) => r.id === registration.id)?.status).toBe("CONFIRMED");
  });

  it("getRegistrationPayment: CANCELLED sem invoiceUrl depois do cancelamento", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    const registration = await registerPaid();
    vi.advanceTimersByTime(3_000);
    await fetch(`http://localhost/api/registrations/${registration.id}/cancel`, {
      method: "POST",
      headers: { Authorization: `Bearer ${participantToken()}` },
    });
    const cancelled = await payment(registration.id, participantToken());
    expect(cancelled.json).toMatchObject({ status: "CANCELLED" });
    expect(cancelled.json.invoiceUrl).toBeUndefined();
  });

  it("getRegistrationPayment: 404 alheia, 403 sem PARTICIPANT, 401 sem token, 400 não UUID", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    const registration = await registerPaid();
    vi.advanceTimersByTime(3_000);
    expect((await payment(registration.id, participant2Token())).status).toBe(404);
    expect((await payment(registration.id, organizerToken())).status).toBe(403);
    expect((await payment(registration.id)).status).toBe(401);
    expect((await payment("nao-uuid", participantToken())).status).toBe(400);
  });
});
