// Roteamento do validador = roteamento do Gateway (S14 research R1, R7; research R14 da S4):
// /registrations/{id}/payment é de Pagamentos, e o resto de /registrations/** é de Inscrições.
import { describe, expect, it } from "vitest";
import { contractFor, matchPath } from "./validator";

describe("contractFor segue o Gateway", () => {
  it.each([
    ["/registrations/abc/payment", "payments"],
    ["/webhooks/asaas", "payments"],
    ["/registrations/abc/cancel", "registrations"],
    ["/registrations/abc", "registrations"],
    ["/registrations", "registrations"],
    ["/activities/abc/availability", "registrations"],
    ["/activities", "core"],
    ["/events", "core"],
  ])("%s → %s", (path, expected) => {
    expect(contractFor(path)).toBe(expected);
  });

  it("matchPath encontra o caminho do pagamento no contrato de Pagamentos", () => {
    expect(matchPath("/registrations/2f1c/payment")).toEqual({
      contract: "payments",
      template: "/registrations/{registrationId}/payment",
    });
  });
});
