"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useAuth } from "react-oidc-context";
import { NotFoundError } from "@/api/errors";
import type { Activity, Registration } from "@/api/types";
import { useApi } from "@/api/use-api";
import { hasRole } from "@/auth/roles";
import { formatPeriod } from "@/lib/datetime";
import { isActive, type AvailabilityState } from "@/lib/participation";
import { needsPayment, paymentView } from "@/lib/payment";
import { isFree } from "@/lib/price";
import {
  changedStatus,
  isTracked,
  POLL_FAILURE_NOTICE,
  POLL_FAILURES_BEFORE_NOTICE,
} from "@/lib/registration-sync";
import { useLoad } from "@/lib/use-load";
import { usePayments } from "@/lib/use-payments";
import { usePolling } from "@/lib/use-polling";
import { ActivityCard } from "./ActivityCard";
import { ApiErrorView } from "./ApiErrorBoundary";
import { EndedSection } from "./EndedSection";
import { ErrorState } from "./ErrorState";
import { LoadingState } from "./LoadingState";

/**
 * Página de um evento da programação: atividades publicadas com a disponibilidade de
 * Inscrições, composta no cliente (RF04, FR-003), e o estado da pessoa em cada uma (FR-013).
 * S14: o pagamento da inscrição (prazo e link) e a consulta periódica enquanto houver
 * inscrição aguardando pagamento (research R3, R4).
 */
export function EventActivities({ eventId }: { eventId: string }) {
  const { core, registrations } = useApi();
  const auth = useAuth();
  const isParticipant = hasRole(auth.user?.access_token, "PARTICIPANT");
  const [now, setNow] = useState(() => Date.now());

  const { state, setState, reload } = useLoad(async () => {
    const [events, activities, mine] = await Promise.all([
      core.listPublishedEvents(),
      core.listPublishedActivities(eventId),
      isParticipant ? registrations.listMyRegistrations() : Promise.resolve([] as Registration[]),
    ]);
    return { event: events.find((e) => e.eventId === eventId), activities, mine };
  }, [core, registrations, eventId, isParticipant]);

  const [availability, setAvailability] = useState<Record<string, AvailabilityState>>({});

  const loadAvailability = useCallback(
    (activityId: string) => {
      setAvailability((prev) => ({ ...prev, [activityId]: { status: "loading" } }));
      registrations.getActivityAvailability(activityId).then(
        (data) => setAvailability((prev) => ({ ...prev, [activityId]: { status: "ready", data } })),
        (error) =>
          setAvailability((prev) => ({
            ...prev,
            [activityId]:
              error instanceof NotFoundError ? { status: "pending" } : { status: "error", error },
          })),
      );
    },
    [registrations],
  );

  const activities = state.status === "ready" ? state.data.activities : undefined;
  useEffect(() => {
    // Disponibilidades em paralelo, depois da lista de atividades (research R5).
    activities?.forEach((a) => loadAvailability(a.activityId));
  }, [activities, loadAvailability]);

  const payments = usePayments();
  const loadPayment = payments.load;
  const paidActivity = useCallback(
    (activityId: string) => {
      const a = activities?.find((x) => x.activityId === activityId);
      return a !== undefined && !isFree(a.price);
    },
    [activities],
  );
  const mine = state.status === "ready" ? state.data.mine : undefined;
  const activeMine = useMemo(() => mine?.filter((r) => isActive(r.status)) ?? [], [mine]);
  useEffect(() => {
    // Pagamento das inscrições que o exibem, ao carregar a página (S14 research R3).
    activeMine
      .filter((r) => needsPayment(r, paidActivity(r.activityId)))
      .forEach((r) => void loadPayment(r.id));
    // só ao carregar: a consulta periódica cuida das mudanças depois
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activities]);

  // Consulta periódica enquanto houver inscrição aguardando pagamento ou na fila (FR-009):
  // o estado vem de Inscrições, e a atividade cuja inscrição mudou recarrega a disponibilidade.
  const mineRef = useRef<Registration[]>([]);
  useEffect(() => {
    mineRef.current = mine ?? [];
  }, [mine]);
  const tracking = activeMine.some(isTracked);
  const { failures } = usePolling(async () => {
    const latest = await registrations.listMyRegistrations();
    const changed = changedStatus(mineRef.current, latest);
    mineRef.current = latest;
    setNow(Date.now());
    setState((s) =>
      s.status === "ready" ? { status: "ready", data: { ...s.data, mine: latest } } : s,
    );
    new Set(changed.map((r) => r.activityId)).forEach((id) => loadAvailability(id));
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

  /** Recarrega a pessoa e a disponibilidade de uma atividade (após recusa, FR-011). */
  const refresh = useCallback(
    async (activityId: string) => {
      loadAvailability(activityId);
      if (!isParticipant) return;
      const mine = await registrations.listMyRegistrations().catch(() => undefined);
      if (mine)
        setState((s) =>
          s.status === "ready" ? { status: "ready", data: { ...s.data, mine } } : s,
        );
    },
    [isParticipant, loadAvailability, registrations, setState],
  );

  /** A inscrição devolvida passa a ser o estado da pessoa na atividade (FR-010). */
  const registered = (registration: Registration) => {
    setState((s) =>
      s.status === "ready"
        ? { status: "ready", data: { ...s.data, mine: [registration, ...s.data.mine] } }
        : s,
    );
    loadAvailability(registration.activityId);
    if (needsPayment(registration, paidActivity(registration.activityId)))
      void loadPayment(registration.id);
  };

  /** Cancelamento feito: a inscrição devolvida substitui a local, e a vaga é relida (FR-013). */
  const cancelled = (registration: Registration) => {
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
    loadAvailability(registration.activityId);
  };

  if (state.status === "loading") return <LoadingState />;
  if (state.status === "error")
    return (
      <ApiErrorView
        error={state.error}
        onRetry={() => {
          setNow(Date.now());
          reload();
        }}
      />
    );
  const { event } = state.data;
  if (!event) return <ErrorState title="Não encontrado" message="Evento não encontrado." />;

  const myActive = (a: Activity) => activeMine.find((r) => r.activityId === a.activityId);
  const card = (a: Activity) => {
    const reg = myActive(a);
    return (
      <ActivityCard
        key={a.activityId}
        activity={a}
        availability={availability[a.activityId] ?? { status: "loading" }}
        myRegistration={reg}
        isParticipant={isParticipant}
        now={now}
        onReloadAvailability={() => loadAvailability(a.activityId)}
        onRegistered={(registration) => registered(registration)}
        onRefused={() => refresh(a.activityId)}
        payment={
          reg ? paymentView(reg, !isFree(a.price), payments.resultOf(reg.id), now) : undefined
        }
        onRetryPayment={() => reg && void loadPayment(reg.id)}
        onCancelled={cancelled}
        onCancelRefused={() => refresh(a.activityId)}
      />
    );
  };
  const list = state.data.activities;
  const current = list.filter((a) => Date.parse(a.endsAt) >= now);
  const ended = list.filter((a) => Date.parse(a.endsAt) < now);

  return (
    <section className="flex flex-col gap-4">
      <header className="flex flex-col gap-1">
        <h1 className="text-2xl font-semibold">{event.title}</h1>
        <p className="text-sm">{formatPeriod(event.startsAt, event.endsAt)}</p>
        <p>{event.description}</p>
      </header>
      <h2 className="text-xl font-semibold">Atividades</h2>
      {failures >= POLL_FAILURES_BEFORE_NOTICE && (
        <p className="text-sm text-warning" role="status">
          {POLL_FAILURE_NOTICE}
        </p>
      )}
      {list.length === 0 && <p>Nenhuma atividade publicada neste evento.</p>}
      <div className="flex flex-col gap-3">{current.map(card)}</div>
      <EndedSection count={ended.length}>
        <div className="flex flex-col gap-3">{ended.map(card)}</div>
      </EndedSection>
    </section>
  );
}
