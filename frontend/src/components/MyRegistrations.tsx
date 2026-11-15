"use client";

import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import { useApi } from "@/api/use-api";
import { canCancel } from "@/lib/cancellation";
import { formatDateTime } from "@/lib/datetime";
import { needsPayment, paymentView } from "@/lib/payment";
import { isFree } from "@/lib/price";
import {
  changedStatus,
  isTracked,
  POLL_FAILURE_NOTICE,
  POLL_FAILURES_BEFORE_NOTICE,
} from "@/lib/registration-sync";
import type { Registration } from "@/api/types";
import { useLoad } from "@/lib/use-load";
import { usePayments } from "@/lib/use-payments";
import { usePolling } from "@/lib/use-polling";
import { ApiErrorView } from "./ApiErrorBoundary";
import { CancelDialog } from "./CancelDialog";
import { LoadingState } from "./LoadingState";
import { PaymentInfo } from "./PaymentInfo";
import { RegistrationStatusChip } from "./RegistrationStatusChip";

/**
 * Inscrições da pessoa, compostas no cliente com a programação do Núcleo (research R8).
 * Mantém a ordem do contrato (mais recente primeiro) e o estado atual a cada abertura (FR-017).
 * S14: o pagamento de cada inscrição (prazo e link) e a consulta periódica enquanto houver
 * inscrição aguardando pagamento (research R3, R4).
 */
export function MyRegistrations() {
  const { core, registrations } = useApi();
  const { state, setState, reload } = useLoad(async () => {
    const [mine, activities, events] = await Promise.all([
      registrations.listMyRegistrations(),
      core.listPublishedActivities(),
      core.listPublishedEvents(),
    ]);
    return { mine, activities, events };
  }, [core, registrations]);

  const payments = usePayments();
  // relógio para o prazo vencido (overdue): atualizado a cada ciclo da consulta
  const [now, setNow] = useState(() => Date.now());
  const loadPayment = payments.load;
  const data = state.status === "ready" ? state.data : undefined;
  /** Atividade desconhecida (fora da programação) conta como gratuita: não consulta Pagamentos. */
  const paidActivity = (activityId: string) => {
    const activity = data?.activities.find((a) => a.activityId === activityId);
    return activity !== undefined && !isFree(activity.price);
  };

  useEffect(() => {
    // Pagamento das inscrições que o exibem, ao carregar a tela (S14 research R3).
    data?.mine
      .filter((r) => needsPayment(r, paidActivity(r.activityId)))
      .forEach((r) => void loadPayment(r.id));
    // só ao carregar: a consulta periódica cuida das mudanças depois
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data?.activities]);

  // Consulta periódica enquanto houver inscrição aguardando pagamento ou na fila (FR-009).
  const mineRef = useRef<Registration[]>([]);
  useEffect(() => {
    mineRef.current = data?.mine ?? [];
  }, [data?.mine]);
  const tracking = data?.mine.some(isTracked) ?? false;
  const { failures } = usePolling(async () => {
    const latest = await registrations.listMyRegistrations();
    const changed = changedStatus(mineRef.current, latest);
    mineRef.current = latest;
    setNow(Date.now());
    setState((s) =>
      s.status === "ready" ? { status: "ready", data: { ...s.data, mine: latest } } : s,
    );
    await Promise.all(
      latest
        .filter(
          (r) =>
            r.status === "PENDING_PAYMENT" ||
            (changed.includes(r) && needsPayment(r, paidActivity(r.activityId))),
        )
        .map((r) => loadPayment(r.id, { keepOnError: true })),
    );
  }, tracking);

  /** Cancelamento feito: a inscrição devolvida substitui a local (FR-013). */
  const cancelled = (registration: Registration) =>
    setState((s) =>
      s.status === "ready"
        ? {
            status: "ready",
            data: {
              ...s.data,
              mine: s.data.mine.map((r) => (r.id === registration.id ? registration : r)),
            },
          }
        : s,
    );

  /** Recusa do cancelamento: relê as inscrições (FR-014). */
  const refreshMine = async () => {
    const latest = await registrations.listMyRegistrations().catch(() => undefined);
    if (latest)
      setState((s) =>
        s.status === "ready" ? { status: "ready", data: { ...s.data, mine: latest } } : s,
      );
  };

  return (
    <section className="flex flex-col gap-4">
      <h1 className="text-2xl font-semibold">Minhas inscrições</h1>
      {failures >= POLL_FAILURES_BEFORE_NOTICE && (
        <p className="text-sm text-warning" role="status">
          {POLL_FAILURE_NOTICE}
        </p>
      )}
      {state.status === "loading" && <LoadingState />}
      {state.status === "error" && <ApiErrorView error={state.error} onRetry={reload} />}
      {state.status === "ready" && state.data.mine.length === 0 && (
        <div className="flex flex-col gap-2">
          <p>Você ainda não tem inscrições.</p>
          <Link className="underline" href="/">
            Ver programação
          </Link>
        </div>
      )}
      {state.status === "ready" && state.data.mine.length > 0 && (
        <ul className="flex flex-col gap-3">
          {state.data.mine.map((r) => {
            const activity = state.data.activities.find((a) => a.activityId === r.activityId);
            const event = activity && state.data.events.find((e) => e.eventId === activity.eventId);
            const title = activity?.title ?? "Atividade não disponível";
            const payment = paymentView(
              r,
              paidActivity(r.activityId),
              payments.resultOf(r.id),
              now,
            );
            return (
              <li key={r.id}>
                <article
                  aria-label={title}
                  className="flex flex-wrap items-center gap-x-4 gap-y-1 rounded-lg border border-default-200 p-4"
                >
                  <div className="flex flex-col gap-1">
                    {activity ? (
                      <Link
                        className="font-medium underline"
                        href={`/event?id=${activity.eventId}`}
                      >
                        {activity.title}
                      </Link>
                    ) : (
                      <span className="font-medium">{title}</span>
                    )}
                    {event && <span className="text-sm">{event.title}</span>}
                    {activity && (
                      <span className="text-sm">{formatDateTime(activity.startsAt)}</span>
                    )}
                    <PaymentInfo view={payment} onRetry={() => void loadPayment(r.id)} />
                  </div>
                  <div className="ml-auto flex flex-wrap items-center gap-2">
                    <RegistrationStatusChip status={r.status} />
                    {canCancel(r, activity, now) && (
                      <CancelDialog
                        registration={r}
                        activityTitle={title}
                        paid={paidActivity(r.activityId)}
                        onCancelled={cancelled}
                        onRefusal={() => void refreshMine()}
                      />
                    )}
                  </div>
                </article>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
