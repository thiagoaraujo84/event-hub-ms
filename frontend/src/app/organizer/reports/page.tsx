"use client";

import { useSearchParams } from "next/navigation";
import { Suspense } from "react";
import { ErrorState } from "@/components/ErrorState";
import { EventReport } from "@/components/EventReport";

function ReportPage() {
  const id = useSearchParams().get("id");
  return id ? (
    <EventReport key={id} eventId={id} />
  ) : (
    <ErrorState title="Não encontrado" message="Selecione um evento para consultar o relatório." />
  );
}

export default function Page() {
  return (
    <Suspense>
      <ReportPage />
    </Suspense>
  );
}
