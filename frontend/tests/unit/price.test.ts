import { describe, expect, it } from "vitest";
import { formatPrice, parsePrice, toPriceInput } from "@/lib/price";

const CONTRACT = /^\d{1,7}\.\d{2}$/;

describe("parsePrice", () => {
  it.each([
    ["25,5", "25.50"],
    ["0", "0.00"],
    ["1.234,56", "1234.56"],
    ["25.50", "25.50"],
    [" R$ 10 ", "10.00"],
    ["007,10", "7.10"],
  ])("%s -> %s", (input, expected) => {
    const out = parsePrice(input);
    expect(out).toBe(expected);
    expect(out).toMatch(CONTRACT);
  });

  it.each(["-1", "", "abc", "1,234", "12345678", "1,2,3"])("%s é inválido", (input) => {
    expect(parsePrice(input)).toBeNull();
  });
});

describe("exibição", () => {
  it("formata em reais e volta para a digitação", () => {
    expect(formatPrice("25.50")).toBe("R$ 25,50");
    expect(toPriceInput("1234.56")).toBe("1234,56");
  });
});
