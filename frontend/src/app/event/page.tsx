"use client";

import { useSearchParams } from "next/navigation";
import { Suspense } from "react";
import { RequireAuth } from "@/auth/require-auth";
import { ErrorState } from "@/components/ErrorState";
import { EventActivities } from "@/components/EventActivities";

// /event?id=… (exportação estática: o id vai na query string, S12 research R2).
function EventPage() {
  const id = useSearchParams().get("id");
  return id ? (
    <EventActivities eventId={id} />
  ) : (
    <ErrorState title="Não encontrado" message="Evento não encontrado." />
  );
}

export default function Page() {
  return (
    <Suspense>
      <RequireAuth>
        <EventPage />
      </RequireAuth>
    </Suspense>
  );
}
