import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import type { RegistrationStatus } from "@/api/types";
import { RegistrationStatusChip } from "@/components/RegistrationStatusChip";

// Rótulos dos seis estados do PRD §8.1 (FR-015; contracts/ui-routes.md §3).
const CASES: [RegistrationStatus, string][] = [
  ["CONFIRMED", "Confirmada"],
  ["WAITLISTED", "Na lista de espera"],
  ["PENDING_PAYMENT", "Aguardando pagamento"],
  ["PAYMENT_REJECTED", "Pagamento recusado"],
  ["EXPIRED", "Expirada"],
  ["CANCELLED", "Cancelada"],
];

describe("RegistrationStatusChip", () => {
  it.each(CASES)("%s -> %s", (status, label) => {
    render(<RegistrationStatusChip status={status} />);
    expect(screen.getByText(label, { exact: true })).toBeInTheDocument();
  });
});
