import {
  CalendarDateTime,
  getLocalTimeZone,
  parseZonedDateTime,
  toZoned,
} from "@internationalized/date";
import { describe, expect, it } from "vitest";
import { fromRfc3339, toRfc3339 } from "@/lib/datetime";

const RFC3339_OFFSET = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?[+-]\d{2}:\d{2}$/;

describe("datetime", () => {
  it("converte para RFC 3339 com offset explícito, sem nome de fuso", () => {
    const z = parseZonedDateTime("2026-12-01T09:00[America/Fortaleza]");
    const s = toRfc3339(z);
    expect(s).toBe("2026-12-01T09:00:00-03:00");
    expect(s).toMatch(RFC3339_OFFSET);
  });

  it("ida e volta preserva o instante, em qualquer fuso", () => {
    const original = "2026-12-01T09:00:00-03:00";
    for (const tz of ["America/Fortaleza", "UTC", "Asia/Tokyo"]) {
      const z = fromRfc3339(original, tz);
      expect(z.toDate().getTime()).toBe(new Date(original).getTime());
      expect(new Date(toRfc3339(z)).getTime()).toBe(new Date(original).getTime());
    }
  });

  it("aceita Z (UTC) vindo do backend", () => {
    const z = fromRfc3339("2026-12-01T12:00:00Z", "America/Fortaleza");
    expect(z.hour).toBe(9);
  });

  it("data sem fuso (campo vazio editado) sai com o offset do navegador", () => {
    const local = new CalendarDateTime(2027, 3, 1, 9, 0);
    const s = toRfc3339(local);
    expect(s).toMatch(RFC3339_OFFSET);
    expect(new Date(s).getTime()).toBe(toZoned(local, getLocalTimeZone()).toDate().getTime());
  });
});
