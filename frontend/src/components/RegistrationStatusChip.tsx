import { Chip } from "@heroui/react";
import type { RegistrationStatus } from "@/api/types";

// Estados do PRD §8.1 (FR-015). Os rótulos fazem parte do contrato do T34
// (specs/008-participant-web-ui/contracts/ui-routes.md §3). O Record não compila se faltar estado.
const LABEL: Record<RegistrationStatus, string> = {
  CONFIRMED: "Confirmada",
  WAITLISTED: "Na lista de espera",
  PENDING_PAYMENT: "Aguardando pagamento",
  PAYMENT_REJECTED: "Pagamento recusado",
  EXPIRED: "Expirada",
  CANCELLED: "Cancelada",
};

const COLOR = {
  CONFIRMED: "success",
  WAITLISTED: "accent",
  PENDING_PAYMENT: "warning",
  PAYMENT_REJECTED: "danger",
  EXPIRED: "default",
  CANCELLED: "default",
} as const satisfies Record<RegistrationStatus, string>;

export const registrationStatusLabel = (status: RegistrationStatus) => LABEL[status];

export function RegistrationStatusChip({ status }: { status: RegistrationStatus }) {
  return (
    <Chip color={COLOR[status]} size="sm" variant="soft">
      {LABEL[status]}
    </Chip>
  );
}
