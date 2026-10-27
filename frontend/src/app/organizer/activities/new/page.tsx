"use client";

import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense } from "react";
import { ActivityForm } from "@/components/ActivityForm";
import { ErrorState } from "@/components/ErrorState";

function NewActivityPage() {
  const router = useRouter();
  const eventId = useSearchParams().get("eventId");
  if (!eventId)
    return <ErrorState title="Evento não informado" message="Volte à área do organizador." />;

  const back = `/organizer/event?id=${eventId}`;
  return (
    <section className="flex flex-col gap-4">
      <Link className="text-sm underline" href={back}>
        ← Evento
      </Link>
      <h1 className="text-2xl font-semibold">Nova atividade</h1>
      <ActivityForm
        eventId={eventId}
        draftKey={`/organizer/activities/new?eventId=${eventId}`}
        onCreated={() => router.push(back)}
      />
    </section>
  );
}

export default function Page() {
  return (
    <Suspense>
      <NewActivityPage />
    </Suspense>
  );
}
