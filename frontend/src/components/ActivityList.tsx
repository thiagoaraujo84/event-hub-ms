"use client";

import { Table } from "@heroui/react";
import Link from "next/link";
import type { Activity, Event } from "@/api/types";
import { useApi } from "@/api/use-api";
import { formatPeriod } from "@/lib/datetime";
import { formatPrice, isFree } from "@/lib/price";
import { useLoad } from "@/lib/use-load";
import { ApiErrorView } from "./ApiErrorBoundary";
import { LoadingState } from "./LoadingState";
import { PublishButton } from "./PublishButton";
import { StatusChip } from "./StatusChip";

/** Atividades de um evento, com publicação por linha (FR-012, FR-014). */
export function ActivityList({ event }: { event: Event }) {
  const api = useApi().core;
  const { state, setState, reload } = useLoad(
    () => api.listEventActivities(event.eventId),
    [api, event.eventId],
  );

  const replace = (updated: Activity) =>
    state.status === "ready" &&
    setState({
      status: "ready",
      data: state.data.map((a) => (a.activityId === updated.activityId ? updated : a)),
    });

  return (
    <section className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-3">
        <h2 className="text-xl font-semibold">Atividades</h2>
        <Link
          className="ml-auto rounded-md bg-accent px-3 py-1.5 text-sm text-accent-foreground"
          href={`/organizer/activities/new?eventId=${event.eventId}`}
        >
          Nova atividade
        </Link>
      </div>
      {state.status === "loading" && <LoadingState />}
      {state.status === "error" && <ApiErrorView error={state.error} onRetry={reload} />}
      {state.status === "ready" && state.data.length === 0 && <p>Nenhuma atividade ainda.</p>}
      {state.status === "ready" && state.data.length > 0 && (
        <Table>
          <Table.ScrollContainer>
            <Table.Content aria-label="Atividades" className="min-w-[900px]">
              <Table.Header>
                <Table.Column isRowHeader>Atividade</Table.Column>
                <Table.Column>Horário</Table.Column>
                <Table.Column>Preço</Table.Column>
                <Table.Column>Capacidade</Table.Column>
                <Table.Column>Inscrições</Table.Column>
                <Table.Column>Lista de espera</Table.Column>
                <Table.Column>Status</Table.Column>
                <Table.Column>Ações</Table.Column>
              </Table.Header>
              <Table.Body>
                {state.data.map((a) => (
                  <Table.Row key={a.activityId} id={a.activityId}>
                    <Table.Cell>{a.title}</Table.Cell>
                    <Table.Cell>{formatPeriod(a.startsAt, a.endsAt)}</Table.Cell>
                    <Table.Cell>{isFree(a.price) ? "Gratuita" : formatPrice(a.price)}</Table.Cell>
                    <Table.Cell>{a.capacity}</Table.Cell>
                    <Table.Cell>
                      {formatPeriod(a.registrationOpensAt, a.registrationClosesAt)}
                    </Table.Cell>
                    <Table.Cell>{a.waitlistEnabled ? "Sim" : "Não"}</Table.Cell>
                    <Table.Cell>
                      <StatusChip status={a.status} />
                    </Table.Cell>
                    <Table.Cell>
                      <PublishButton
                        label={`a atividade “${a.title}”`}
                        status={a.status}
                        onPublish={() => api.publishActivity(a.activityId)}
                        onPublished={replace}
                      />
                    </Table.Cell>
                  </Table.Row>
                ))}
              </Table.Body>
            </Table.Content>
          </Table.ScrollContainer>
        </Table>
      )}
    </section>
  );
}
