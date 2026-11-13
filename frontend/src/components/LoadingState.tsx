import { Spinner } from "@heroui/react";

export function LoadingState({ label = "Carregando…" }: { label?: string }) {
  return (
    <div className="flex items-center gap-2 py-6" role="status">
      <Spinner size="sm" />
      <span>{label}</span>
    </div>
  );
}
