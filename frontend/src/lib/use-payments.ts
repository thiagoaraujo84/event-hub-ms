"use client";

// Pagamento de cada inscrição exibida (S14 research R3): consulta Pagamentos por inscrição e guarda o
// resultado. 404 é o estado normal antes de Pagamentos saber da inscrição, não erro (FR-005).
import { useCallback, useState } from "react";
import { ForbiddenError, NotFoundError } from "@/api/errors";
import { useApi } from "@/api/use-api";
import type { PaymentResult } from "./payment";

export interface LoadPaymentOptions {
  /** Na consulta periódica, um erro passageiro não apaga um resultado já exibido (Edge Cases). */
  keepOnError?: boolean;
}

export function usePayments() {
  const { payments } = useApi();
  const [results, setResults] = useState<Record<string, PaymentResult>>({});

  const load = useCallback(
    async (registrationId: string, { keepOnError = false }: LoadPaymentOptions = {}) => {
      let result: PaymentResult;
      try {
        result = { status: "ok", data: await payments.getRegistrationPayment(registrationId) };
      } catch (error) {
        if (error instanceof NotFoundError) result = { status: "notFound" };
        else if (error instanceof ForbiddenError) result = { status: "forbidden" };
        else result = { status: "error", error };
      }
      setResults((prev) =>
        result.status === "error" && keepOnError && prev[registrationId]
          ? prev
          : { ...prev, [registrationId]: result },
      );
    },
    [payments],
  );

  const resultOf = useCallback(
    (registrationId: string): PaymentResult => results[registrationId] ?? { status: "skipped" },
    [results],
  );

  return { results, resultOf, load };
}
