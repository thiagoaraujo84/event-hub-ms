"use client";

import { AlertDialog, Button } from "@heroui/react";
import { useRef, useState } from "react";
import { UnauthorizedError } from "@/api/errors";
import type { Registration } from "@/api/types";
import { useApi } from "@/api/use-api";
import { cancelEffect } from "@/lib/cancellation";
import { cancellationErrorMessage, isCancellationRefusal } from "@/lib/registration-errors";

/**
 * Cancelamento com confirmação (S14 FR-011 a FR-014). A operação já é idempotente no backend
 * (200 em inscrição já CANCELLED), por isso não leva chave; o botão fica bloqueado durante o
 * pedido para não haver duplo envio (research R5).
 */
export function CancelDialog({
  registration,
  activityTitle,
  paid,
  onCancelled,
  onRefusal,
}: {
  registration: Registration;
  activityTitle: string;
  paid: boolean;
  /** Inscrição devolvida (CANCELLED): a tela a guarda e recarrega a disponibilidade (FR-013). */
  onCancelled: (registration: Registration) => void;
  /** Recusa definitiva (422 cancellation-closed, 404): a tela recarrega o estado (FR-014). */
  onRefusal: () => void;
}) {
  const { registrations } = useApi();
  const [open, setOpen] = useState(false);
  const [inFlight, setInFlight] = useState(false);
  const sending = useRef(false);
  const [error, setError] = useState<string | null>(null);

  function openChange(next: boolean) {
    if (sending.current) return;
    setError(null);
    setOpen(next);
  }

  async function confirm() {
    if (sending.current) return;
    sending.current = true;
    setInFlight(true);
    setError(null);
    try {
      const cancelled = await registrations.cancelRegistration(registration.id);
      setOpen(false);
      onCancelled(cancelled);
    } catch (e) {
      if (e instanceof UnauthorizedError) {
        setOpen(false); // o useApi já levou ao login
      } else {
        setError(cancellationErrorMessage(e));
        if (isCancellationRefusal(e)) onRefusal();
      }
    } finally {
      sending.current = false;
      setInFlight(false);
    }
  }

  return (
    <AlertDialog isOpen={open} onOpenChange={openChange}>
      <Button size="sm" variant="secondary">
        Cancelar inscrição
      </Button>
      <AlertDialog.Backdrop>
        <AlertDialog.Container>
          <AlertDialog.Dialog className="sm:max-w-[420px]">
            <AlertDialog.Header>
              <AlertDialog.Heading>{`Cancelar a inscrição em “${activityTitle}”?`}</AlertDialog.Heading>
            </AlertDialog.Header>
            <AlertDialog.Body>
              <p>{cancelEffect(registration.status, paid)}</p>
              {error && (
                <p className="text-sm text-danger" role="alert">
                  {error}
                </p>
              )}
            </AlertDialog.Body>
            <AlertDialog.Footer>
              <Button slot="close" variant="tertiary" isDisabled={inFlight}>
                Voltar
              </Button>
              <Button variant="danger" isPending={inFlight} isDisabled={inFlight} onPress={confirm}>
                Confirmar cancelamento
              </Button>
            </AlertDialog.Footer>
          </AlertDialog.Dialog>
        </AlertDialog.Container>
      </AlertDialog.Backdrop>
    </AlertDialog>
  );
}
