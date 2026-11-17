"use client";

import Link from "next/link";
import { useApi } from "@/api/use-api";
import { formatDateTime } from "@/lib/datetime";
import { useLoad } from "@/lib/use-load";
import { ApiErrorView } from "./ApiErrorBoundary";
import { LoadingState } from "./LoadingState";
import { RegistrationStatusChip } from "./RegistrationStatusChip";

/**
 * Inscrições da pessoa, compostas no cliente com a programação do Núcleo (research R8).
 * Mantém a ordem do contrato (mais recente primeiro) e o estado atual a cada abertura (FR-017).
 */
export function MyRegistrations() {
  const { core, registrations } = useApi();
  const { state, reload } = useLoad(async () => {
    const [mine, activities, events] = await Promise.all([
      registrations.listMyRegistrations(),
      core.listPublishedActivities(),
      core.listPublishedEvents(),
    ]);
    return { mine, activities, events };
  }, [core, registrations]);

  return (
    <section className="flex flex-col gap-4">
      <h1 className="text-2xl font-semibold">Minhas inscrições</h1>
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
            return (
              <li
                key={r.id}
                className="flex flex-wrap items-center gap-x-4 gap-y-1 rounded-lg border border-default-200 p-4"
              >
                <div className="flex flex-col gap-1">
                  {activity ? (
                    <Link className="font-medium underline" href={`/event?id=${activity.eventId}`}>
                      {activity.title}
                    </Link>
                  ) : (
                    <span className="font-medium">Atividade não disponível</span>
                  )}
                  {event && <span className="text-sm">{event.title}</span>}
                  {activity && <span className="text-sm">{formatDateTime(activity.startsAt)}</span>}
                </div>
                <div className="ml-auto">
                  <RegistrationStatusChip status={r.status} />
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
