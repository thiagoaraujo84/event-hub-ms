"use client";

import { AlertDialog, Button } from "@heroui/react";
import { useState } from "react";
import { ProblemError } from "@/api/errors";
import type { Status } from "@/api/types";

/**
 * Publicação com confirmação (FR-011, FR-014). Mostra o estado devolvido pelo backend;
 * uma recusa de domínio (409) aparece junto ao botão e nada muda (cenário 4.6).
 */
export function PublishButton<T extends { status: Status }>({
  label,
  status,
  onPublish,
  onPublished,
}: {
  label: string;
  status: Status;
  onPublish: () => Promise<T>;
  onPublished: (result: T) => void;
}) {
  const [open, setOpen] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  if (status !== "DRAFT") return null;

  async function confirm() {
    setPending(true);
    setError(null);
    try {
      const result = await onPublish();
      setOpen(false);
      onPublished(result);
    } catch (e) {
      setOpen(false);
      setError(e instanceof ProblemError && e.detail ? e.detail : "Não foi possível publicar.");
    } finally {
      setPending(false);
    }
  }

  return (
    <div className="flex flex-col items-start gap-1">
      <AlertDialog isOpen={open} onOpenChange={setOpen}>
        <Button size="sm">Publicar</Button>
        <AlertDialog.Backdrop>
          <AlertDialog.Container>
            <AlertDialog.Dialog className="sm:max-w-[420px]">
              <AlertDialog.Header>
                <AlertDialog.Heading>Publicar {label}?</AlertDialog.Heading>
              </AlertDialog.Header>
              <AlertDialog.Body>
                <p>Depois de publicado, o conteúdo fica visível na consulta pública.</p>
              </AlertDialog.Body>
              <AlertDialog.Footer>
                <Button slot="close" variant="tertiary">
                  Cancelar
                </Button>
                <Button isPending={pending} onPress={confirm}>
                  Confirmar publicação
                </Button>
              </AlertDialog.Footer>
            </AlertDialog.Dialog>
          </AlertDialog.Container>
        </AlertDialog.Backdrop>
      </AlertDialog>
      {error && (
        <p className="text-sm text-danger" role="alert">
          {error}
        </p>
      )}
    </div>
  );
}
