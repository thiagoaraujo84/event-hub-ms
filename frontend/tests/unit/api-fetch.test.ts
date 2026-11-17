import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import { createApiFetch } from "@/api/api-fetch";
import {
  ForbiddenError,
  NetworkError,
  NotFoundError,
  ProblemError,
  UnauthorizedError,
} from "@/api/errors";
import { server } from "../../mocks/node";

const URL_ = "*/api/me/organizations";

function client(token = "t1", renew = vi.fn(async () => undefined as string | undefined)) {
  let current: string | undefined = token;
  const api = createApiFetch({
    getAccessToken: () => current,
    renew: async () => {
      const t = await renew();
      if (t) current = t;
      return t;
    },
  });
  return { api, renew };
}

describe("apiFetch", () => {
  it("(a) envia o Bearer e nenhum cabeçalho de identidade", async () => {
    let headers: Headers | undefined;
    server.use(
      http.get(URL_, ({ request }) => {
        headers = request.headers;
        return HttpResponse.json([]);
      }),
    );
    const { api } = client("abc");
    await api("get", "/me/organizations");
    expect(headers?.get("authorization")).toBe("Bearer abc");
    for (const h of ["x-user-id", "x-user-roles", "x-user", "x-forwarded-user"]) {
      expect(headers?.has(h)).toBe(false);
    }
  });

  it("(b1) com 401, renova uma vez e repete com o token novo, sem erro", async () => {
    const seen: (string | null)[] = [];
    server.use(
      http.get(URL_, ({ request }) => {
        const auth = request.headers.get("authorization");
        seen.push(auth);
        return auth === "Bearer novo"
          ? HttpResponse.json([{ ok: 1 }])
          : new HttpResponse(null, { status: 401 });
      }),
    );
    const renew = vi.fn(async () => "novo" as string | undefined);
    const { api } = client("velho", renew);
    await expect(api("get", "/me/organizations")).resolves.toEqual([{ ok: 1 }]);
    expect(renew).toHaveBeenCalledTimes(1);
    expect(seen).toEqual(["Bearer velho", "Bearer novo"]);
  });

  it("(b2) se a renovação falhar, lança UnauthorizedError sem reenviar", async () => {
    let calls = 0;
    server.use(
      http.get(URL_, () => {
        calls++;
        return new HttpResponse(null, { status: 401 });
      }),
    );
    const renew = vi.fn(async () => {
      throw new Error("login_required");
    });
    const { api } = client("velho", renew as never);
    await expect(api("get", "/me/organizations")).rejects.toBeInstanceOf(UnauthorizedError);
    expect(calls).toBe(1);
  });

  it("(b2) se o 401 se repetir após renovar, lança UnauthorizedError sem terceiro envio", async () => {
    let calls = 0;
    server.use(
      http.get(URL_, () => {
        calls++;
        return new HttpResponse(null, { status: 401 });
      }),
    );
    const { api } = client(
      "velho",
      vi.fn(async () => "novo"),
    );
    await expect(api("get", "/me/organizations")).rejects.toBeInstanceOf(UnauthorizedError);
    expect(calls).toBe(2);
  });

  it("(c) 403 vira ForbiddenError e 404 vira NotFoundError", async () => {
    server.use(http.get(URL_, () => new HttpResponse(null, { status: 403 })));
    await expect(client().api("get", "/me/organizations")).rejects.toBeInstanceOf(ForbiddenError);
    server.use(http.get(URL_, () => new HttpResponse(null, { status: 404 })));
    await expect(client().api("get", "/me/organizations")).rejects.toBeInstanceOf(NotFoundError);
  });

  it("(d) Problem Details vira ProblemError com fieldErrors", async () => {
    server.use(
      http.post("*/api/organizations/:id/events", () =>
        HttpResponse.json(
          {
            type: "https://eventhub.local/problems/validation",
            title: "Dados inválidos",
            status: 400,
            errors: [
              { field: "endsAt", message: "O término deve ser posterior ao início." },
              { field: "title", message: "Obrigatório." },
            ],
          },
          { status: 400, headers: { "content-type": "application/problem+json" } },
        ),
      ),
    );
    const err = await client()
      .api<never>("post", "/organizations/{organizationId}/events", {
        params: { organizationId: "x" },
        body: {},
      })
      .catch((e: ProblemError) => e);
    expect(err).toBeInstanceOf(ProblemError);
    expect(err.status).toBe(400);
    expect(err.type).toBe("https://eventhub.local/problems/validation");
    expect(err.fieldErrors).toEqual({
      endsAt: "O término deve ser posterior ao início.",
      title: "Obrigatório.",
    });
  });

  it("(e) falha de rede vira NetworkError", async () => {
    server.use(http.get(URL_, () => HttpResponse.error()));
    await expect(client().api("get", "/me/organizations")).rejects.toBeInstanceOf(NetworkError);
  });

  it("(S13 a) monta a query string codificada e omite valores indefinidos", async () => {
    let search = "";
    server.use(
      http.get("*/api/activities", ({ request }) => {
        search = new URL(request.url).search;
        return HttpResponse.json([]);
      }),
    );
    await client().api("get", "/activities", { query: { eventId: "a b&c" } });
    expect(search).toBe("?eventId=a+b%26c");
    await client().api("get", "/activities", { query: { eventId: undefined } });
    expect(search).toBe("");
  });

  it("(S13 b) envia a Idempotency-Key e repete a mesma após 401 com renovação", async () => {
    const keys: (string | null)[] = [];
    server.use(
      http.post("*/api/registrations", ({ request }) => {
        keys.push(request.headers.get("idempotency-key"));
        return request.headers.get("authorization") === "Bearer novo"
          ? HttpResponse.json({}, { status: 201 })
          : new HttpResponse(null, { status: 401 });
      }),
    );
    const { api } = client(
      "velho",
      vi.fn(async () => "novo"),
    );
    await api("post", "/registrations", {
      body: { activityId: "x" },
      headers: { "Idempotency-Key": "k-1" },
    });
    expect(keys).toEqual(["k-1", "k-1"]);
  });

  it("(S13 c) não envia cabeçalhos além de Accept, Authorization, Content-Type e Idempotency-Key", async () => {
    let names: string[] = [];
    server.use(
      http.post("*/api/registrations", ({ request }) => {
        names = [...request.headers.keys()];
        return HttpResponse.json({}, { status: 201 });
      }),
    );
    await client().api("post", "/registrations", {
      body: { activityId: "x" },
      headers: { "Idempotency-Key": "k-2" },
    });
    const allowed = ["accept", "authorization", "content-type", "idempotency-key"];
    // cabeçalhos que o próprio runtime acrescenta (não vêm do cliente)
    const runtime = [
      "content-length",
      "user-agent",
      "accept-encoding",
      "accept-language",
      "connection",
      "host",
      "sec-fetch-mode",
    ];
    expect(names.filter((n) => !allowed.includes(n) && !runtime.includes(n))).toEqual([]);
    expect(names).toEqual(expect.arrayContaining(allowed));
  });

  it("substitui os parâmetros do caminho com encoding", async () => {
    let path = "";
    server.use(
      http.get("*/api/events/:id", ({ request }) => {
        path = new URL(request.url).pathname;
        return HttpResponse.json({});
      }),
    );
    await client().api("get", "/events/{eventId}", { params: { eventId: "a b" } });
    expect(path).toBe("/api/events/a%20b");
  });
});
