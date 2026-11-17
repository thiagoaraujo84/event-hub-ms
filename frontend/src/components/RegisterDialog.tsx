"use client";

import { AlertDialog, Button } from "@heroui/react";
import { useState } from "react";
import { UnauthorizedError } from "@/api/errors";
import type { Registration } from "@/api/types";
import { useApi } from "@/api/use-api";
import { formatPrice, isFree } from "@/lib/price";
import { isDefinitive, registrationErrorMessage } from "@/lib/registration-errors";

const LABEL = { register: "Inscrever-se", waitlist: "Entrar na lista de espera" } as const;

/**
 * Inscrição com confirmação (FR-008). A chave de idempotência nasce ao abrir a confirmação e
 * vale para todas as tentativas do mesmo pedido (FR-009, research R3): falha de rede ou 5xx
 * mantém o diálogo aberto e a chave; sucesso ou recusa definitiva a descartam.
 * Em atividade paga, a confirmação mostra o preço e avisa que a vaga só é confirmada após o
 * pagamento (S14 FR-002); a chave e as recusas são as mesmas (FR-003).
 */
export function RegisterDialog({
  activityId,
  title,
  mode,
  price,
  onRegistered,
  onRefused,
}: {
  activityId: string;
  title: string;
  mode: "register" | "waitlist";
  /** Preço da atividade no formato do contrato ("25.00"); ausente ou zero é gratuita. */
  price?: string;
  onRegistered: (registration: Registration) => void;
  /** Recusa do backend: o card mostra a mensagem e recarrega (FR-011). */
  onRefused: (message: string) => void;
}) {
  const { registrations } = useApi();
  const paid = price !== undefined && !isFree(price);
  const [open, setOpen] = useState(false);
  const [key, setKey] = useState<string | null>(null);
  const [inFlight, setInFlight] = useState(false);
  const [error, setError] = useState<string | null>(null);

  function openChange(next: boolean) {
    if (inFlight) return;
    if (next && !key) setKey(crypto.randomUUID());
    setError(null);
    setOpen(next);
  }

  async function confirm() {
    if (inFlight || !key) return;
    setInFlight(true);
    setError(null);
    try {
      const registration = await registrations.createRegistration(activityId, key);
      setKey(null);
      setOpen(false);
      onRegistered(registration);
    } catch (e) {
      if (e instanceof UnauthorizedError) {
        setOpen(false); // o useApi já levou ao login
      } else if (isDefinitive(e)) {
        setKey(null);
        setOpen(false);
        onRefused(registrationErrorMessage(e));
      } else {
        setError(registrationErrorMessage(e));
      }
    } finally {
      setInFlight(false);
    }
  }

  return (
    <AlertDialog isOpen={open} onOpenChange={openChange}>
      <Button size="sm">{LABEL[mode]}</Button>
      <AlertDialog.Backdrop>
        <AlertDialog.Container>
          <AlertDialog.Dialog className="sm:max-w-[420px]">
            <AlertDialog.Header>
              <AlertDialog.Heading>
                {mode === "register"
                  ? `Inscrever-se em “${title}”?`
                  : `Entrar na lista de espera de “${title}”?`}
              </AlertDialog.Heading>
            </AlertDialog.Header>
            <AlertDialog.Body>
              <p>
                {mode === "register"
                  ? paid
                    ? "Sua vaga é reservada na hora, se ainda houver vaga."
                    : "Sua vaga é confirmada na hora, se ainda houver vaga."
                  : paid
                    ? "Você entra no fim da fila e recebe a fatura quando uma vaga for liberada."
                    : "Você entra no fim da fila e é confirmado quando uma vaga for liberada."}
              </p>
              {paid && price && (
                <>
                  <p>
                    Valor: <strong>{formatPrice(price)}</strong>
                  </p>
                  <p>
                    A vaga fica reservada até o prazo de pagamento e só é confirmada após o
                    pagamento aprovado.
                  </p>
                </>
              )}
              {error && (
                <p className="text-sm text-danger" role="alert">
                  {error}
                </p>
              )}
            </AlertDialog.Body>
            <AlertDialog.Footer>
              <Button slot="close" variant="tertiary" isDisabled={inFlight}>
                Cancelar
              </Button>
              <Button isPending={inFlight} isDisabled={inFlight} onPress={confirm}>
                Confirmar inscrição
              </Button>
            </AlertDialog.Footer>
          </AlertDialog.Dialog>
        </AlertDialog.Container>
      </AlertDialog.Backdrop>
    </AlertDialog>
  );
}
