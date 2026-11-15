"use client";

import { Button, Link } from "@heroui/react";
import { formatDateTime } from "@/lib/datetime";
import type { PaymentView } from "@/lib/payment";

/** Link para a fatura do provedor: sempre em nova aba, sem referrer (S14 research R3, FR-006). */
function InvoiceLink({ url, children }: { url: string; children: string }) {
  return (
    <Link href={url} target="_blank" rel="noopener noreferrer" className="text-sm underline">
      {children}
    </Link>
  );
}

function Deadline({ expiresAt }: { expiresAt?: string }) {
  return expiresAt ? <span className="text-sm">Pagar até {formatDateTime(expiresAt)}</span> : null;
}

/**
 * Situação do pagamento de uma inscrição. Os textos fazem parte do contrato do T35
 * (contracts/ui-routes.md §3). A UI não decide confirmação nem expiração (FR-022).
 */
export function PaymentInfo({ view, onRetry }: { view: PaymentView; onRetry: () => void }) {
  switch (view.kind) {
    case "none":
      return null;
    case "creating":
      return (
        <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
          <span className="text-sm">Gerando cobrança…</span>
          <Deadline expiresAt={view.expiresAt} />
        </div>
      );
    case "payable":
      return (
        <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
          <InvoiceLink url={view.url}>Pagar fatura</InvoiceLink>
          <Deadline expiresAt={view.expiresAt} />
        </div>
      );
    case "overdue":
      return <span className="text-sm">Prazo encerrado; aguardando o sistema</span>;
    case "unavailable":
      return (
        <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
          <span className="text-sm">Link de pagamento indisponível no momento</span>
          <Button size="sm" variant="secondary" onPress={onRetry}>
            Tentar de novo
          </Button>
          <Deadline expiresAt={view.expiresAt} />
        </div>
      );
    case "forbidden":
      return <span className="text-sm text-danger">Acesso negado</span>;
    case "receipt":
      return <InvoiceLink url={view.url}>Ver fatura</InvoiceLink>;
  }
}
