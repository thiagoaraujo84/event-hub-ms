"use client";

import Link from "next/link";
import { useState } from "react";
import type { Event } from "@/api/types";
import { useApi } from "@/api/use-api";
import { formatPeriod } from "@/lib/datetime";
import { useLoad } from "@/lib/use-load";
import { ApiErrorView } from "./ApiErrorBoundary";
import { EndedSection } from "./EndedSection";
import { LoadingState } from "./LoadingState";

function EventItem({ event }: { event: Event }) {
  return (
    <li className="flex flex-col gap-1 rounded-lg border border-default-200 p-4">
      <Link className="text-lg font-medium underline" href={`/event?id=${event.eventId}`}>
        {event.title}
      </Link>
      <span className="text-sm">{formatPeriod(event.startsAt, event.endsAt)}</span>
    </li>
  );
}

/** Programação: eventos publicados ativos e a seção "Encerradas" (RF04, FR-001, FR-001a). */
export function Programme() {
  const api = useApi().core;
  const [now, setNow] = useState(() => Date.now());
  const { state, reload } = useLoad(() => api.listPublishedEvents(), [api]);

  const retry = () => {
    setNow(Date.now());
    reload();
  };

  // O contrato já devolve os eventos ordenados por início.
  const events = state.status === "ready" ? state.data : [];
  const active = events.filter((e) => Date.parse(e.endsAt) >= now);
  const ended = events.filter((e) => Date.parse(e.endsAt) < now);

  return (
    <section className="flex flex-col gap-4">
      <h1 className="text-2xl font-semibold">Programação</h1>
      {state.status === "loading" && <LoadingState />}
      {state.status === "error" && <ApiErrorView error={state.error} onRetry={retry} />}
      {state.status === "ready" && active.length === 0 && (
        <p>Nenhum evento publicado no momento.</p>
      )}
      {active.length > 0 && (
        <ul className="flex flex-col gap-3">
          {active.map((e) => (
            <EventItem key={e.eventId} event={e} />
          ))}
        </ul>
      )}
      <EndedSection count={ended.length}>
        <ul className="flex flex-col gap-3">
          {ended.map((e) => (
            <EventItem key={e.eventId} event={e} />
          ))}
        </ul>
      </EndedSection>
    </section>
  );
}
