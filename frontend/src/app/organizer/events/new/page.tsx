"use client";

import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense } from "react";
import { EventForm } from "@/components/EventForm";
import { ErrorState } from "@/components/ErrorState";

function NewEventPage() {
  const router = useRouter();
  const organizationId = useSearchParams().get("organizationId");
  if (!organizationId)
    return <ErrorState title="Organização não informada" message="Volte à área do organizador." />;

  return (
    <section className="flex flex-col gap-4">
      <Link className="text-sm underline" href={`/organizer?organizationId=${organizationId}`}>
        ← Área do organizador
      </Link>
      <h1 className="text-2xl font-semibold">Novo evento</h1>
      <EventForm
        organizationId={organizationId}
        draftKey={`/organizer/events/new?organizationId=${organizationId}`}
        onCreated={(event) => router.push(`/organizer/event?id=${event.eventId}`)}
      />
    </section>
  );
}

export default function Page() {
  return (
    <Suspense>
      <NewEventPage />
    </Suspense>
  );
}
