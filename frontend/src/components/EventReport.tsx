"use client";

import { Button } from "@heroui/react";
import Link from "next/link";
import { useState } from "react";
import { useApi } from "@/api/use-api";
import { useLoad } from "@/lib/use-load";
import { ApiErrorView } from "./ApiErrorBoundary";
import { LoadingState } from "./LoadingState";

const statusLabels = {
  WAITLISTED: "Na fila",
  PENDING_PAYMENT: "Aguardando pagamento",
  CONFIRMED: "Confirmadas",
  CANCELLED: "Canceladas",
  EXPIRED: "Expiradas",
  PAYMENT_REJECTED: "Pagamento recusado",
};
const count = (value: number | null) => (value === null ? "Indisponível" : value);
const instant = (value: string | null) =>
  value ? new Date(value).toLocaleString("pt-BR") : "Sem atualização observada";

export function EventReport({ eventId }: { eventId: string }) {
  const api = useApi();
  const [offset, setOffset] = useState(0);
  const { state, reload } = useLoad(
    () => api.reports.getEventReport(eventId, 50, offset),
    [api, eventId, offset],
  );
  if (state.status === "loading") return <LoadingState label="Carregando relatório…" />;
  if (state.status === "error")
    return (
      <ApiErrorView
        error={state.error}
        onRetry={reload}
        notFoundMessage="Relatório não encontrado ou sem acesso. O evento e seu vínculo podem ainda estar sendo processados."
      />
    );
  const report = state.data;
  const page = Math.floor(report.page.offset / report.page.limit) + 1;
  const pages = Math.max(1, Math.ceil(report.page.totalActivities / report.page.limit));
  return (
    <section className="flex flex-col gap-6">
      <Link
        className="text-sm underline"
        href={`/organizer/event?id=${encodeURIComponent(eventId)}`}
      >
        ← Voltar ao evento
      </Link>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold">Relatório do evento</h1>
        <Button variant="secondary" onPress={reload}>
          Atualizar
        </Button>
      </div>
      <div className="rounded-lg border border-border p-4 text-sm">
        <p>
          Indicadores dos eventos recebidos desde {instant(report.collectionStartedAt)}. O histórico
          anterior pode estar incompleto.
        </p>
        <p>Última atualização observada: {instant(report.lastUpdatedAt)}.</p>
        <p>
          Consulta gerada em {instant(report.generatedAt)}. Novas alterações podem ainda estar em
          processamento.
        </p>
        {(!report.coverage.registrationFailures ||
          !report.coverage.paymentFailures ||
          !report.coverage.attendance) && (
          <p>
            Métricas marcadas como indisponíveis aguardam integração dos eventos correspondentes.
          </p>
        )}
      </div>
      <section aria-labelledby="registration-counts">
        <h2 id="registration-counts" className="mb-3 text-xl font-semibold">
          Inscrições
        </h2>
        <p className="mb-3">Total observado: {report.registrations.totalObserved}</p>
        <dl className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {Object.entries(statusLabels).map(([status, label]) => (
            <div className="rounded-lg border border-border p-4" key={status}>
              <dt className="text-sm">{label}</dt>
              <dd className="mt-1 text-xl font-semibold">
                {count(report.registrations.byStatus[status as keyof typeof statusLabels])}
              </dd>
            </div>
          ))}
        </dl>
      </section>
      <section aria-labelledby="payment-counts">
        <h2 id="payment-counts" className="mb-3 text-xl font-semibold">
          Pagamentos e presença
        </h2>
        <dl className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {Object.entries({
            "Pagamentos aprovados": report.payments.approved,
            "Pagamentos recusados": report.payments.refused,
            "Pagamentos expirados": report.payments.expired,
            "Falhas de pagamento": report.payments.failed,
            "Check-ins": report.checkedIn,
          }).map(([label, value]) => (
            <div className="rounded-lg border border-border p-4" key={label}>
              <dt className="text-sm">{label}</dt>
              <dd className="mt-1 text-xl font-semibold">{count(value)}</dd>
            </div>
          ))}
        </dl>
      </section>
      <section aria-labelledby="occupancy">
        <h2 id="occupancy" className="mb-3 text-xl font-semibold">
          Ocupação por atividade
        </h2>
        {report.activities.length === 0 ? (
          <p>Nenhuma atividade observada nesta página.</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <caption className="sr-only">
                Capacidade declarada e ocupação observada por atividade
              </caption>
              <thead>
                <tr>
                  {[
                    "Atividade",
                    "Capacidade declarada",
                    "Vagas ocupadas",
                    "Na fila",
                    "Situação",
                  ].map((label) => (
                    <th className="border-b border-border p-3" scope="col" key={label}>
                      {label}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {report.activities.map((activity) => (
                  <tr key={activity.activityId}>
                    <th scope="row" className="border-b border-border p-3 font-normal">
                      {activity.activityId}
                    </th>
                    <td className="border-b border-border p-3">{activity.declaredCapacity}</td>
                    <td className="border-b border-border p-3">{activity.occupiedSeats}</td>
                    <td className="border-b border-border p-3">{activity.waitlisted}</td>
                    <td className="border-b border-border p-3">
                      {activity.exceedsDeclaredCapacity
                        ? "Acima da capacidade declarada"
                        : "Dentro da capacidade declarada"}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        <nav aria-label="Páginas de atividades" className="mt-4 flex flex-wrap items-center gap-3">
          <Button
            variant="secondary"
            isDisabled={offset === 0}
            onPress={() => setOffset(Math.max(0, offset - 50))}
          >
            Página anterior
          </Button>
          <span>
            Página {page} de {pages}
          </span>
          <Button
            variant="secondary"
            isDisabled={offset + 50 >= report.page.totalActivities}
            onPress={() => setOffset(offset + 50)}
          >
            Próxima página
          </Button>
        </nav>
      </section>
    </section>
  );
}
