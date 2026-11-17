// participationView: qual situação e qual ação mostrar para uma atividade (S13 research R4).
// Só orienta a pessoa; quem decide a reserva é Inscrições (FR-023).
import { describe, expect, it } from "vitest";
import type { Activity, Availability, Registration } from "@/api/types";
import {
  freeSeats,
  isActive,
  participationView,
  type AvailabilityState,
} from "@/lib/participation";

const NOW = Date.parse("2027-03-01T12:00:00Z");
const at = (h: number) => new Date(NOW + h * 3_600_000).toISOString();

const activity = (o: Partial<Activity> = {}): Activity => ({
  activityId: "a1",
  eventId: "e1",
  organizationId: "o1",
  title: "Oficina",
  startsAt: at(24),
  endsAt: at(26),
  price: "0.00",
  capacity: 5,
  registrationOpensAt: at(-24),
  registrationClosesAt: at(23),
  waitlistEnabled: false,
  status: "PUBLISHED",
  publishedAt: at(-48),
  ...o,
});

const ready = (o: Partial<Availability> = {}): AvailabilityState => ({
  status: "ready",
  data: {
    activityId: "a1",
    capacity: 5,
    reserved: 0,
    registrationOpensAt: at(-24),
    registrationClosesAt: at(23),
    ...o,
  },
});

const reg = (status: Registration["status"]): Registration => ({
  id: "r1",
  activityId: "a1",
  status,
  createdAt: at(-1),
});

const view = (
  a: Activity,
  av: AvailabilityState = ready(),
  mine?: Registration,
  isParticipant = true,
) => participationView(a, av, mine, isParticipant, NOW);

describe("participationView", () => {
  it("ended: término no passado vence tudo", () => {
    expect(view(activity({ startsAt: at(-3), endsAt: at(-1) }), ready(), reg("CONFIRMED"))).toEqual(
      { kind: "ended" },
    );
  });

  it.each(["WAITLISTED", "PENDING_PAYMENT", "CONFIRMED"] as const)(
    "registered: inscrição ativa %s aparece no lugar da ação",
    (status) => {
      expect(view(activity(), ready(), reg(status))).toEqual({ kind: "registered", status });
    },
  );

  it.each(["CANCELLED", "EXPIRED", "PAYMENT_REJECTED"] as const)(
    "inscrição %s (terminal) não conta como ativa",
    (status) => {
      expect(view(activity(), ready(), reg(status)).kind).toBe("register");
    },
  );

  describe("atividade paga segue a mesma árvore da gratuita (S14 research R2, FR-001)", () => {
    const paid = (o: Partial<Activity> = {}) => activity({ price: "25.00", ...o });

    it("com vaga: register, com paid", () => {
      expect(view(paid(), ready({ reserved: 4 }))).toEqual({
        kind: "register",
        action: "register",
        paid: true,
      });
    });

    it("lotada com fila: waitlist, com paid", () => {
      expect(view(paid({ waitlistEnabled: true }), ready({ reserved: 5 }))).toEqual({
        kind: "waitlist",
        action: "waitlist",
        paid: true,
      });
    });

    it("lotada sem fila: full", () => {
      expect(view(paid(), ready({ reserved: 5 }))).toEqual({ kind: "full" });
    });

    it("fora da janela: notOpen e closed", () => {
      expect(view(paid(), ready({ registrationOpensAt: at(2) })).kind).toBe("notOpen");
      expect(view(paid(), ready({ registrationClosesAt: at(-1) })).kind).toBe("closed");
    });

    it("sem o papel PARTICIPANT: sem ação", () => {
      expect(view(paid(), ready(), undefined, false)).toEqual({ kind: "register", paid: true });
    });
  });

  it("pending: disponibilidade ainda não replicada (404)", () => {
    expect(view(activity(), { status: "pending" })).toEqual({ kind: "pending" });
  });

  it("unavailable: outro erro ao ler a disponibilidade", () => {
    expect(view(activity(), { status: "error", error: new Error("x") })).toEqual({
      kind: "unavailable",
    });
  });

  it("notOpen: antes da abertura, com a data da disponibilidade", () => {
    expect(view(activity(), ready({ registrationOpensAt: at(2) }))).toEqual({
      kind: "notOpen",
      opensAt: at(2),
    });
  });

  it("closed: no encerramento ou depois (a janela usada é a da disponibilidade)", () => {
    expect(view(activity(), ready({ registrationClosesAt: at(0) })).kind).toBe("closed");
    expect(view(activity(), ready({ registrationClosesAt: at(-1) })).kind).toBe("closed");
  });

  it("register: há vaga livre", () => {
    expect(view(activity(), ready({ reserved: 4 }))).toEqual({
      kind: "register",
      action: "register",
      paid: false,
    });
  });

  it("waitlist: sem vaga e com lista de espera", () => {
    expect(view(activity({ waitlistEnabled: true }), ready({ reserved: 5 }))).toEqual({
      kind: "waitlist",
      action: "waitlist",
      paid: false,
    });
  });

  it("full: sem vaga e sem lista de espera", () => {
    expect(view(activity(), ready({ reserved: 5 }))).toEqual({ kind: "full" });
  });

  it("sem o papel PARTICIPANT: mesma situação, sem ação", () => {
    expect(view(activity(), ready(), undefined, false)).toEqual({ kind: "register", paid: false });
    expect(
      view(activity({ waitlistEnabled: true }), ready({ reserved: 5 }), undefined, false),
    ).toEqual({ kind: "waitlist", paid: false });
  });
});

describe("freeSeats e isActive", () => {
  it("vagas livres usam a capacidade efetiva da disponibilidade e nunca ficam negativas", () => {
    expect(freeSeats({ capacity: 5, reserved: 2 })).toBe(3);
    expect(freeSeats({ capacity: 2, reserved: 3 })).toBe(0);
  });

  it("estados ativos são WAITLISTED, PENDING_PAYMENT e CONFIRMED", () => {
    expect(["WAITLISTED", "PENDING_PAYMENT", "CONFIRMED"].every((s) => isActive(s as never))).toBe(
      true,
    );
    expect(["CANCELLED", "EXPIRED", "PAYMENT_REJECTED"].some((s) => isActive(s as never))).toBe(
      false,
    );
  });
});
