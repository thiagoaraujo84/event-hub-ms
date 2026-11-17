// O dublê de Inscrições segue contracts/http/registrations.openapi.yaml (S13: FR-020, FR-021, SC-004).
// A correção de uma divergência é sempre no dublê; o contrato é da S2/S3/S4.
import { describe, expect, it } from "vitest";
import { REGISTRATIONS_ROUTES } from "@/api/registrations";
import { db } from "../../mocks/db";
import { addActivity, addEvent, addRegistration, hours, iso } from "../fixtures";
import { organizerToken, participant2Token, participantToken, SEED } from "../helpers";
import { contracts, hasOperation, validateResponse } from "./validator";

async function call(
  method: string,
  path: string,
  template: string,
  token?: string,
  options: { body?: unknown; key?: string } = {},
) {
  const response = await fetch(`http://localhost/api${path}`, {
    method,
    headers: {
      ...(token && { Authorization: `Bearer ${token}` }),
      ...(options.body !== undefined && { "Content-Type": "application/json" }),
      ...(options.key && { "Idempotency-Key": options.key }),
    },
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
  });
  const json = await response.json();
  validateResponse(method, template, response.status, json, "registrations");
  return { status: response.status, json };
}

const register = (activityId: string, token = participantToken(), key = crypto.randomUUID()) =>
  call("POST", "/registrations", "/registrations", token, { body: { activityId }, key });

describe("cliente usa só operações do contrato de Inscrições", () => {
  it.each(Object.entries(REGISTRATIONS_ROUTES))("%s", (_, { method, path }) => {
    expect(hasOperation(method, path, "registrations")).toBe(true);
  });

  it("as operações sem tela são só as da S14 (consulta individual e cancelamento)", () => {
    const used = new Set(Object.values(REGISTRATIONS_ROUTES).map((r) => `${r.method} ${r.path}`));
    const declared = Object.entries(contracts.registrations.paths).flatMap(([path, ops]) =>
      Object.keys(ops)
        .filter((m) => ["get", "post", "put", "patch", "delete"].includes(m))
        .map((m) => `${m} ${path}`),
    );
    expect(declared.filter((d) => !used.has(d)).sort()).toEqual(
      ["get /registrations/{registrationId}", "post /registrations/{registrationId}/cancel"].sort(),
    );
  });
});

describe("dublê de Inscrições x contrato", () => {
  it("getActivityAvailability: 200, 401, 404 (não publicada)", async () => {
    const event = addEvent();
    const activity = addActivity(event, { capacity: 3 });
    const draft = addActivity(event, { status: "DRAFT", publishedAt: null });
    addRegistration(activity, SEED.participant2);
    const t = "/activities/{activityId}/availability";
    const ok = await call(
      "GET",
      `/activities/${activity.activityId}/availability`,
      t,
      participantToken(),
    );
    expect(ok.json).toMatchObject({ activityId: activity.activityId, capacity: 3, reserved: 1 });
    expect((await call("GET", `/activities/${activity.activityId}/availability`, t)).status).toBe(
      401,
    );
    expect(
      (await call("GET", `/activities/${draft.activityId}/availability`, t, participantToken()))
        .status,
    ).toBe(404);
  });

  it("createRegistration: 201 CONFIRMED e repetição com a mesma chave devolve a mesma inscrição", async () => {
    const activity = addActivity(addEvent());
    const key = crypto.randomUUID();
    const first = await register(activity.activityId, participantToken(), key);
    expect(first.status).toBe(201);
    expect(first.json.status).toBe("CONFIRMED");
    const again = await register(activity.activityId, participantToken(), key);
    expect(again.status).toBe(201);
    expect(again.json.id).toBe(first.json.id);
    expect(db.registrations.filter((r) => r.activityId === activity.activityId)).toHaveLength(1);
  });

  it("createRegistration: 201 WAITLISTED sem vaga com lista de espera; 409 activity-full sem lista", async () => {
    const event = addEvent();
    const withQueue = addActivity(event, { capacity: 1, waitlistEnabled: true });
    const noQueue = addActivity(event, { capacity: 1 });
    addRegistration(withQueue, SEED.participant2);
    addRegistration(noQueue, SEED.participant2);
    expect((await register(withQueue.activityId)).json.status).toBe("WAITLISTED");
    const full = await register(noQueue.activityId);
    expect(full.status).toBe(409);
    expect(full.json.type).toBe("https://eventhub.local/problems/activity-full");
  });

  it("createRegistration: 409 already-registered para inscrição ativa", async () => {
    const activity = addActivity(addEvent());
    await register(activity.activityId);
    const dup = await register(activity.activityId);
    expect(dup.status).toBe(409);
    expect(dup.json.type).toBe("https://eventhub.local/problems/already-registered");
  });

  it("createRegistration: 422 registration-not-open e registration-closed", async () => {
    const event = addEvent();
    const future = addActivity(event, { registrationOpensAt: iso(hours(1)) });
    const closed = addActivity(event, {
      registrationOpensAt: iso(-hours(48)),
      registrationClosesAt: iso(-hours(1)),
    });
    const a = await register(future.activityId);
    expect(a.status).toBe(422);
    expect(a.json.type).toBe("https://eventhub.local/problems/registration-not-open");
    const b = await register(closed.activityId);
    expect(b.status).toBe(422);
    expect(b.json.type).toBe("https://eventhub.local/problems/registration-closed");
  });

  it("createRegistration: 201 PENDING_PAYMENT com expiresAt em atividade paga", async () => {
    const paid = addActivity(addEvent(), { price: "25.00" });
    const created = await register(paid.activityId);
    expect(created.json.status).toBe("PENDING_PAYMENT");
    expect(created.json.expiresAt).toEqual(expect.any(String));
  });

  it("createRegistration: 400 sem chave, 401, 403 sem PARTICIPANT, 404 desconhecida", async () => {
    const activity = addActivity(addEvent());
    const noKey = await call("POST", "/registrations", "/registrations", participantToken(), {
      body: { activityId: activity.activityId },
    });
    expect(noKey.status).toBe(400);
    expect(
      (
        await call("POST", "/registrations", "/registrations", undefined, {
          body: { activityId: activity.activityId },
          key: "k",
        })
      ).status,
    ).toBe(401);
    expect((await register(activity.activityId, organizerToken())).status).toBe(403);
    expect((await register(crypto.randomUUID())).status).toBe(404);
  });

  it("listMyRegistrations: 200 só com as do sub, da mais recente para a mais antiga; 401", async () => {
    const event = addEvent();
    const a = addActivity(event);
    const b = addActivity(event);
    await register(a.activityId);
    await new Promise((r) => setTimeout(r, 5));
    await register(b.activityId);
    await register(a.activityId, participant2Token());
    const mine = await call("GET", "/registrations", "/registrations", participantToken());
    expect((mine.json as { activityId: string }[]).map((r) => r.activityId)).toEqual([
      b.activityId,
      a.activityId,
    ]);
    expect((await call("GET", "/registrations", "/registrations")).status).toBe(401);
  });
});
