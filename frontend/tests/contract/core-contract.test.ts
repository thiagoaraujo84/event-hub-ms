// O dublê do Núcleo segue o contrato (FR-018, FR-020, SC-003, SC-004).
// A correção de uma divergência é sempre no dublê; o contrato só muda com revisão da S1.
import { describe, expect, it } from "vitest";
import { CORE_ROUTES } from "@/api/core";
import { db, SEED_IDS } from "../../mocks/db";
import { makeToken, organizerToken, participantToken, SEED } from "../helpers";
import { contract, hasOperation, validateResponse } from "./validator";

async function call(
  method: string,
  path: string,
  template: string,
  token?: string,
  body?: unknown,
) {
  const response = await fetch(`http://localhost/api${path}`, {
    method,
    headers: {
      ...(token && { Authorization: `Bearer ${token}` }),
      ...(body !== undefined && { "Content-Type": "application/json" }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const json = await response.json();
  validateResponse(method, template, response.status, json);
  return { status: response.status, json };
}

const ORG = SEED_IDS.organization;
const EVENT_INPUT = {
  title: "Semana de TI",
  description: "Aberta ao público",
  startsAt: "2026-12-01T09:00:00-03:00",
  endsAt: "2026-12-03T18:00:00-03:00",
};
const ACTIVITY_INPUT = {
  title: "Oficina",
  startsAt: "2026-12-01T09:00:00-03:00",
  endsAt: "2026-12-01T12:00:00-03:00",
  price: "0.00",
  capacity: 30,
  registrationOpensAt: "2026-11-01T09:00:00-03:00",
  registrationClosesAt: "2026-11-30T18:00:00-03:00",
  waitlistEnabled: false,
};

async function createEvent() {
  return (
    await call(
      "POST",
      `/organizations/${ORG}/events`,
      "/organizations/{organizationId}/events",
      organizerToken(),
      EVENT_INPUT,
    )
  ).json as { eventId: string };
}

describe("cliente usa só operações do contrato", () => {
  it.each(Object.entries(CORE_ROUTES))("%s", (_, { method, path }) => {
    expect(hasOperation(method, path)).toBe(true);
  });

  it("toda operação do contrato é usada pela UI (nenhuma sobrando)", () => {
    const used = new Set(Object.values(CORE_ROUTES).map((r) => `${r.method} ${r.path}`));
    const declared = Object.entries(contract.paths).flatMap(([path, ops]) =>
      Object.keys(ops)
        .filter((m) => ["get", "post", "put", "patch", "delete"].includes(m))
        .map((m) => `${m} ${path}`),
    );
    // getActivity existe para chamada direta à API; edição veio da S1 e ainda não tem tela.
    // A consulta pública (GET /events e GET /activities) é usada pela S13.
    expect(declared.filter((d) => !used.has(d)).sort()).toEqual(
      [
        "get /activities/{activityId}",
        "put /events/{eventId}",
        "put /activities/{activityId}",
      ].sort(),
    );
  });
});

describe("validador", () => {
  it("recusa status não declarado", () => {
    expect(() => validateResponse("get", "/me/organizations", 418, {})).toThrow(
      /não declara o status 418/,
    );
  });

  it("recusa corpo fora do schema", () => {
    expect(() =>
      validateResponse("get", "/me/organizations", 200, [{ organizationId: 1 }]),
    ).toThrow();
  });
});

describe("consulta pública do dublê x contrato (S13)", () => {
  async function publishedWithActivity() {
    const { eventId } = await createEvent();
    const created = await call(
      "POST",
      `/events/${eventId}/activities`,
      "/events/{eventId}/activities",
      organizerToken(),
      ACTIVITY_INPUT,
    );
    const draft = await call(
      "POST",
      `/events/${eventId}/activities`,
      "/events/{eventId}/activities",
      organizerToken(),
      { ...ACTIVITY_INPUT, title: "Rascunho" },
    );
    await call("POST", `/events/${eventId}/publish`, "/events/{eventId}/publish", organizerToken());
    await call(
      "POST",
      `/activities/${created.json.activityId}/publish`,
      "/activities/{activityId}/publish",
      organizerToken(),
    );
    return {
      eventId,
      activityId: created.json.activityId as string,
      draftId: draft.json.activityId as string,
    };
  }

  it("listPublishedEvents: 200 só com PUBLISHED, 401", async () => {
    const { eventId } = await publishedWithActivity();
    const draft = await createEvent();
    const list = await call("GET", "/events", "/events", participantToken());
    const ids = (list.json as { eventId: string }[]).map((e) => e.eventId);
    expect(ids).toContain(eventId);
    expect(ids).not.toContain(draft.eventId);
    expect((await call("GET", "/events", "/events")).status).toBe(401);
  });

  it("listPublishedActivities: 200 só com PUBLISHED de evento PUBLISHED, filtro eventId, 401", async () => {
    const { eventId, activityId, draftId } = await publishedWithActivity();
    const other = await publishedWithActivity();
    const all = await call("GET", "/activities", "/activities", participantToken());
    const allIds = (all.json as { activityId: string }[]).map((a) => a.activityId);
    expect(allIds).toEqual(expect.arrayContaining([activityId, other.activityId]));
    expect(allIds).not.toContain(draftId);
    const filtered = await call(
      "GET",
      `/activities?eventId=${eventId}`,
      "/activities",
      participantToken(),
    );
    expect((filtered.json as { activityId: string }[]).map((a) => a.activityId)).toEqual([
      activityId,
    ]);
    expect((await call("GET", "/activities", "/activities")).status).toBe(401);
  });
});

describe("dublê do Núcleo x contrato", () => {
  it("listMyOrganizations: 200 e 401", async () => {
    expect(
      (await call("GET", "/me/organizations", "/me/organizations", organizerToken())).status,
    ).toBe(200);
    expect((await call("GET", "/me/organizations", "/me/organizations")).status).toBe(401);
  });

  it("listOrganizationEvents: 200, 401, 403, 404", async () => {
    const t = "/organizations/{organizationId}/events";
    expect((await call("GET", `/organizations/${ORG}/events`, t, organizerToken())).status).toBe(
      200,
    );
    expect((await call("GET", `/organizations/${ORG}/events`, t)).status).toBe(401);
    expect((await call("GET", `/organizations/${ORG}/events`, t, participantToken())).status).toBe(
      403,
    );
    expect(
      (await call("GET", `/organizations/${crypto.randomUUID()}/events`, t, organizerToken()))
        .status,
    ).toBe(404);
  });

  it("createEvent: 201, 400, 401, 403, 404", async () => {
    const t = "/organizations/{organizationId}/events";
    expect(
      (await call("POST", `/organizations/${ORG}/events`, t, organizerToken(), EVENT_INPUT)).status,
    ).toBe(201);
    const invalid = await call("POST", `/organizations/${ORG}/events`, t, organizerToken(), {
      ...EVENT_INPUT,
      endsAt: "2026-11-30T09:00:00-03:00",
    });
    expect(invalid.status).toBe(400);
    expect(invalid.json.errors).toEqual([{ field: "endsAt", message: expect.any(String) }]);
    expect(
      (await call("POST", `/organizations/${ORG}/events`, t, undefined, EVENT_INPUT)).status,
    ).toBe(401);
    const notMember = makeToken(SEED.participant, ["ORGANIZER"]);
    expect(
      (await call("POST", `/organizations/${ORG}/events`, t, notMember, EVENT_INPUT)).status,
    ).toBe(403);
    expect(
      (
        await call(
          "POST",
          `/organizations/${crypto.randomUUID()}/events`,
          t,
          organizerToken(),
          EVENT_INPUT,
        )
      ).status,
    ).toBe(404);
  });

  it("getEvent: 200, 401, 404 (rascunho invisível a quem não é membro)", async () => {
    const { eventId } = await createEvent();
    expect(
      (await call("GET", `/events/${eventId}`, "/events/{eventId}", organizerToken())).status,
    ).toBe(200);
    expect((await call("GET", `/events/${eventId}`, "/events/{eventId}")).status).toBe(401);
    expect(
      (await call("GET", `/events/${eventId}`, "/events/{eventId}", participantToken())).status,
    ).toBe(404);
  });

  it("publishEvent: 200 idempotente, 401, 403, 404, 409 cancelado", async () => {
    const t = "/events/{eventId}/publish";
    const { eventId } = await createEvent();
    const first = await call("POST", `/events/${eventId}/publish`, t, organizerToken());
    expect(first.json.status).toBe("PUBLISHED");
    const again = await call("POST", `/events/${eventId}/publish`, t, organizerToken());
    expect(again.status).toBe(200);
    expect(again.json.publishedAt).toBe(first.json.publishedAt);
    expect((await call("POST", `/events/${eventId}/publish`, t)).status).toBe(401);
    expect((await call("POST", `/events/${eventId}/publish`, t, participantToken())).status).toBe(
      403,
    );
    expect(
      (await call("POST", `/events/${crypto.randomUUID()}/publish`, t, organizerToken())).status,
    ).toBe(404);
    db.events.find((e) => e.eventId === eventId)!.status = "CANCELLED";
    const cancelled = await call("POST", `/events/${eventId}/publish`, t, organizerToken());
    expect(cancelled.status).toBe(409);
    expect(cancelled.json.type).toBe("https://eventhub.local/problems/event-cancelled");
  });

  it("listEventActivities e createActivity: 200, 201, 400, 401, 403, 404, 409", async () => {
    const t = "/events/{eventId}/activities";
    const { eventId } = await createEvent();
    expect(
      (await call("POST", `/events/${eventId}/activities`, t, organizerToken(), ACTIVITY_INPUT))
        .status,
    ).toBe(201);
    const invalid = await call("POST", `/events/${eventId}/activities`, t, organizerToken(), {
      ...ACTIVITY_INPUT,
      capacity: 0,
      price: "-1",
    });
    expect(invalid.status).toBe(400);
    expect(invalid.json.errors.map((e: { field: string }) => e.field).sort()).toEqual([
      "capacity",
      "price",
    ]);
    const outside = await call("POST", `/events/${eventId}/activities`, t, organizerToken(), {
      ...ACTIVITY_INPUT,
      startsAt: "2026-11-30T09:00:00-03:00",
      endsAt: "2026-12-04T12:00:00-03:00",
      registrationClosesAt: "2026-11-30T10:00:00-03:00",
    });
    expect(outside.status).toBe(400);
    expect(outside.json.errors.map((e: { field: string }) => e.field).sort()).toEqual([
      "endsAt",
      "registrationClosesAt",
      "startsAt",
    ]);
    expect(
      (await call("POST", `/events/${eventId}/activities`, t, undefined, ACTIVITY_INPUT)).status,
    ).toBe(401);
    expect(
      (
        await call(
          "POST",
          `/events/${eventId}/activities`,
          t,
          makeToken(SEED.participant, ["ORGANIZER"]),
          ACTIVITY_INPUT,
        )
      ).status,
    ).toBe(404);
    expect(
      (await call("GET", `/events/${eventId}/activities`, t, organizerToken())).json,
    ).toHaveLength(1);
    expect((await call("GET", `/events/${eventId}/activities`, t)).status).toBe(401);
    expect(
      (await call("GET", `/events/${crypto.randomUUID()}/activities`, t, organizerToken())).status,
    ).toBe(404);

    await call("POST", `/events/${eventId}/publish`, "/events/{eventId}/publish", organizerToken());
    expect(
      (await call("POST", `/events/${eventId}/activities`, t, participantToken(), ACTIVITY_INPUT))
        .status,
    ).toBe(403);
    db.events.find((e) => e.eventId === eventId)!.status = "CANCELLED";
    expect(
      (await call("POST", `/events/${eventId}/activities`, t, organizerToken(), ACTIVITY_INPUT))
        .status,
    ).toBe(409);
  });

  it("getActivity e publishActivity: 200, 401, 403, 404, 409 evento não publicado e atividade cancelada", async () => {
    const { eventId } = await createEvent();
    const created = await call(
      "POST",
      `/events/${eventId}/activities`,
      "/events/{eventId}/activities",
      organizerToken(),
      ACTIVITY_INPUT,
    );
    const id = created.json.activityId as string;
    const t = "/activities/{activityId}/publish";

    expect(
      (await call("GET", `/activities/${id}`, "/activities/{activityId}", organizerToken())).status,
    ).toBe(200);
    expect((await call("GET", `/activities/${id}`, "/activities/{activityId}")).status).toBe(401);
    expect(
      (await call("GET", `/activities/${id}`, "/activities/{activityId}", participantToken()))
        .status,
    ).toBe(404);

    const blocked = await call("POST", `/activities/${id}/publish`, t, organizerToken());
    expect(blocked.status).toBe(409);
    expect(blocked.json.type).toBe("https://eventhub.local/problems/event-not-published");

    await call("POST", `/events/${eventId}/publish`, "/events/{eventId}/publish", organizerToken());
    expect((await call("POST", `/activities/${id}/publish`, t, organizerToken())).json.status).toBe(
      "PUBLISHED",
    );
    expect((await call("POST", `/activities/${id}/publish`, t, organizerToken())).status).toBe(200);
    expect((await call("POST", `/activities/${id}/publish`, t)).status).toBe(401);
    expect((await call("POST", `/activities/${id}/publish`, t, participantToken())).status).toBe(
      403,
    );
    expect(
      (await call("POST", `/activities/${crypto.randomUUID()}/publish`, t, organizerToken()))
        .status,
    ).toBe(404);

    db.activities.find((a) => a.activityId === id)!.status = "CANCELLED";
    const cancelled = await call("POST", `/activities/${id}/publish`, t, organizerToken());
    expect(cancelled.json.type).toBe("https://eventhub.local/problems/activity-cancelled");
  });
});
