import { Chip } from "@heroui/react";
import type { Status } from "@/api/types";

// Rótulos fazem parte do contrato do T33 (contracts/ui-routes.md §3).
const LABEL: Record<Status, string> = {
  DRAFT: "Rascunho",
  PUBLISHED: "Publicado",
  CANCELLED: "Cancelado",
};
const COLOR = { DRAFT: "warning", PUBLISHED: "success", CANCELLED: "danger" } as const;

export function StatusChip({ status }: { status: Status }) {
  return (
    <Chip color={COLOR[status]} size="sm" variant="soft">
      {LABEL[status]}
    </Chip>
  );
}
