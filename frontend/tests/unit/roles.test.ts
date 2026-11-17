import { describe, expect, it } from "vitest";
import { getRoles, hasRole } from "@/auth/roles";
import { makeToken } from "../helpers";

describe("roles", () => {
  it("lê realm_access.roles do payload do access token", () => {
    expect(getRoles(makeToken("u", ["ORGANIZER", "PARTICIPANT"]))).toEqual([
      "ORGANIZER",
      "PARTICIPANT",
    ]);
  });

  it("token sem o claim, malformado ou ausente -> []", () => {
    expect(getRoles(makeToken("u", [], { realm_access: undefined }))).toEqual([]);
    expect(getRoles("nao.e-um.jwt")).toEqual([]);
    expect(getRoles(undefined)).toEqual([]);
  });

  it("lê payload base64url com caracteres fora do ASCII", () => {
    expect(getRoles(makeToken("u", ["ORGANIZER"], { name: "Otávio Ção ~~~ ???" }))).toEqual([
      "ORGANIZER",
    ]);
  });

  it("múltiplos papéis com ORGANIZER têm acesso", () => {
    expect(hasRole(makeToken("u", ["PARTICIPANT", "ORGANIZER"]), "ORGANIZER")).toBe(true);
    expect(hasRole(makeToken("u", ["PARTICIPANT", "ADMIN"]), "ORGANIZER")).toBe(false);
  });
});
