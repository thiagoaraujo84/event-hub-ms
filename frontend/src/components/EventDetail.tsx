"use client";

import Link from "next/link";
import type { Event } from "@/api/types";
import { useApi } from "@/api/use-api";
import { formatPeriod } from "@/lib/datetime";
import { useLoad } from "@/lib/use-load";
import { ActivityList } from "./ActivityList";
import { ApiErrorView } from "./ApiErrorBoundary";
import { LoadingState } from "./LoadingState";
import { PublishButton } from "./PublishButton";
import { StatusChip } from "./StatusChip";

/** Detalhe do evento com publicação (FR-011) e suas atividades (FR-012 a FR-014). */
export function EventDetail({ eventId }: { eventId: string }) {
  const api = useApi().core;
  const { state, setState, reload } = useLoad(() => api.getEvent(eventId), [api, eventId]);

  if (state.status === "loading") return <LoadingState />;
  if (state.status === "error")
    return (
      <ApiErrorView error={state.error} onRetry={reload} notFoundMessage="Evento não encontrado." />
    );

  const event = state.data;
  const published = (e: Event) => setState({ status: "ready", data: e });

  return (
    <section className="flex flex-col gap-4">
      <Link
        className="text-sm underline"
        href={`/organizer?organizationId=${event.organizationId}`}
      >
        ← Área do organizador
      </Link>
      <div className="flex flex-wrap items-center gap-3">
        <h1 className="text-2xl font-semibold">{event.title}</h1>
        <StatusChip status={event.status} />
      </div>
      <p className="text-sm">{formatPeriod(event.startsAt, event.endsAt)}</p>
      <p className="whitespace-pre-line">{event.description}</p>
      <PublishButton
        label={`o evento “${event.title}”`}
        status={event.status}
        onPublish={() => api.publishEvent(event.eventId)}
        onPublished={published}
      />
      <ActivityList event={event} />
      <Link className="text-sm underline" href={`/organizer/reports?id=${event.eventId}`}>
        Ver relatório do evento
      </Link>
    </section>
  );
}
