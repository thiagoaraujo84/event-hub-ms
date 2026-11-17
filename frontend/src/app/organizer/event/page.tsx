"use client";

import { useSearchParams } from "next/navigation";
import { Suspense } from "react";
import { ErrorState } from "@/components/ErrorState";
import { EventDetail } from "@/components/EventDetail";

function EventPage() {
  const id = useSearchParams().get("id");
  return id ? (
    <EventDetail eventId={id} />
  ) : (
    <ErrorState title="Não encontrado" message="Evento não encontrado." />
  );
}

export default function Page() {
  return (
    <Suspense>
      <EventPage />
    </Suspense>
  );
}
