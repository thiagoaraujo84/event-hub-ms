"use client";

import { Button, Table } from "@heroui/react";
import Link from "next/link";
import { useApi } from "@/api/use-api";
import { formatPeriod } from "@/lib/datetime";
import { useLoad } from "@/lib/use-load";
import { ApiErrorView } from "./ApiErrorBoundary";
import { LoadingState } from "./LoadingState";
import { StatusChip } from "./StatusChip";

/** Organizações do organizador e eventos da selecionada (FR-008, FR-009). */
export function OrganizerHome({
  organizationId,
  onSelectOrganization,
}: {
  organizationId: string | null;
  onSelectOrganization: (organizationId: string) => void;
}) {
  const api = useApi().core;
  const orgs = useLoad(() => api.listMyOrganizations(), [api]);

  if (orgs.state.status === "loading") return <LoadingState />;
  if (orgs.state.status === "error")
    return <ApiErrorView error={orgs.state.error} onRetry={orgs.reload} />;

  const organizations = orgs.state.data;
  if (organizations.length === 0)
    return (
      <section className="flex flex-col gap-3">
        <h1 className="text-2xl font-semibold">Área do organizador</h1>
        <p>
          Você ainda não pertence a nenhuma organização. Peça a um administrador para vinculá-lo.
        </p>
      </section>
    );

  const selected =
    organizations.find((o) => o.organizationId === organizationId) ?? organizations[0];

  return (
    <section className="flex flex-col gap-4">
      <h1 className="text-2xl font-semibold">Área do organizador</h1>
      {organizations.length > 1 && (
        <div className="flex flex-wrap gap-2" role="group" aria-label="Organização">
          {organizations.map((o) => (
            <Button
              key={o.organizationId}
              size="sm"
              variant={o.organizationId === selected.organizationId ? "primary" : "secondary"}
              onPress={() => onSelectOrganization(o.organizationId)}
            >
              {o.name}
            </Button>
          ))}
        </div>
      )}
      <div className="flex flex-wrap items-center gap-3">
        <h2 className="text-xl font-semibold">{selected.name}</h2>
        <Link
          className="ml-auto rounded-md bg-accent px-3 py-1.5 text-sm text-accent-foreground"
          href={`/organizer/events/new?organizationId=${selected.organizationId}`}
        >
          Novo evento
        </Link>
      </div>
      <EventList organizationId={selected.organizationId} />
    </section>
  );
}

function EventList({ organizationId }: { organizationId: string }) {
  const api = useApi().core;
  const events = useLoad(() => api.listOrganizationEvents(organizationId), [api, organizationId]);

  if (events.state.status === "loading") return <LoadingState />;
  if (events.state.status === "error")
    return <ApiErrorView error={events.state.error} onRetry={events.reload} />;
  if (events.state.data.length === 0) return <p>Nenhum evento ainda.</p>;

  return (
    <Table>
      <Table.ScrollContainer>
        <Table.Content aria-label="Eventos" className="min-w-[560px]">
          <Table.Header>
            <Table.Column isRowHeader>Evento</Table.Column>
            <Table.Column>Período</Table.Column>
            <Table.Column>Status</Table.Column>
          </Table.Header>
          <Table.Body>
            {events.state.data.map((e) => (
              <Table.Row key={e.eventId} id={e.eventId}>
                <Table.Cell>
                  <Link className="underline" href={`/organizer/event?id=${e.eventId}`}>
                    {e.title}
                  </Link>
                </Table.Cell>
                <Table.Cell>{formatPeriod(e.startsAt, e.endsAt)}</Table.Cell>
                <Table.Cell>
                  <StatusChip status={e.status} />
                </Table.Cell>
              </Table.Row>
            ))}
          </Table.Body>
        </Table.Content>
      </Table.ScrollContainer>
    </Table>
  );
}
