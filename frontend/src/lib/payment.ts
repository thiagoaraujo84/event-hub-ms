// O que mostrar sobre o pagamento de uma inscrição (S14 research R3, data-model PaymentView).
// Só orienta: o prazo e o estado vêm do backend, e a UI não confirma nem expira nada (FR-022).
import type { Payment, Registration } from "@/api/types";

/** Resultado da consulta a Pagamentos (`GET /registrations/{id}/payment`). */
export type PaymentResult =
  | { status: "ok"; data: Payment }
  | { status: "notFound" }
  | { status: "forbidden" }
  | { status: "error"; error: unknown }
  | { status: "skipped" };

export type PaymentView =
  | { kind: "none" }
  | { kind: "creating"; expiresAt?: string }
  | { kind: "payable"; url: string; expiresAt?: string }
  | { kind: "overdue" }
  | { kind: "unavailable"; expiresAt?: string }
  | { kind: "forbidden" }
  | { kind: "receipt"; url: string };

/** Pagamentos só é consultado para inscrição aguardando pagamento ou confirmada paga. */
export const needsPayment = (registration: Registration, paid: boolean) =>
  registration.status === "PENDING_PAYMENT" || (registration.status === "CONFIRMED" && paid);

export function paymentView(
  registration: Registration,
  paid: boolean,
  result: PaymentResult,
  now: number,
): PaymentView {
  if (!needsPayment(registration, paid)) return { kind: "none" };
  if (result.status === "forbidden") return { kind: "forbidden" };

  if (registration.status === "CONFIRMED") {
    const url = result.status === "ok" ? result.data.invoiceUrl : undefined;
    return result.status === "ok" && result.data.status === "APPROVED" && url
      ? { kind: "receipt", url }
      : { kind: "none" };
  }

  const { expiresAt } = registration;
  if (expiresAt && now > Date.parse(expiresAt)) return { kind: "overdue" };
  if (result.status === "error") return { kind: "unavailable", expiresAt };
  if (result.status === "ok" && result.data.status === "CHARGE_CREATED" && result.data.invoiceUrl)
    return { kind: "payable", url: result.data.invoiceUrl, expiresAt };
  return { kind: "creating", expiresAt };
}
