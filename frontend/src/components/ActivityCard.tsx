"use client";

import { Button } from "@heroui/react";
import { useState } from "react";
import type { Activity, Registration } from "@/api/types";
import { formatDateTime, formatPeriod } from "@/lib/datetime";
import { freeSeats, participationView, type AvailabilityState } from "@/lib/participation";
import { canCancel } from "@/lib/cancellation";
import type { PaymentView } from "@/lib/payment";
import { formatPrice, isFree } from "@/lib/price";
import { CancelDialog } from "./CancelDialog";
import { PaymentInfo } from "./PaymentInfo";
import { RegisterDialog } from "./RegisterDialog";
import { RegistrationStatusChip } from "./RegistrationStatusChip";

export interface ActivityCardProps {
  activity: Activity;
  availability: AvailabilityState;
  /** Inscrição ativa da pessoa nesta atividade, se houver (FR-013). */
  myRegistration?: Registration;
  isParticipant: boolean;
  now: number;
  onReloadAvailability: () => void;
  /** Inscrição criada (FR-010): a página guarda o estado e recarrega a disponibilidade. */
  onRegistered: (registration: Registration) => void;
  /** Recusa do backend (FR-011): a página recarrega a disponibilidade e as inscrições. */
  onRefused: () => void;
  /** Pagamento da inscrição da pessoa (S14 research R3); `none` quando não se aplica. */
  payment?: PaymentView;
  onRetryPayment?: () => void;
  /** Cancelamento feito (S14 FR-013): a página guarda o estado e recarrega a disponibilidade. */
  onCancelled?: (registration: Registration) => void;
  /** Recusa do cancelamento (FR-014): a página recarrega a pessoa e a atividade. */
  onCancelRefused?: () => void;
}

/**
 * Uma atividade da programação: horário, preço, vagas, janela, estado da pessoa e ação.
 * Os textos fazem parte do contrato do T34 (contracts/ui-routes.md §3).
 */
export function ActivityCard({
  activity,
  availability,
  myRegistration,
  isParticipant,
  now,
  onReloadAvailability,
  onRegistered,
  onRefused,
  payment = { kind: "none" },
  onRetryPayment = () => {},
  onCancelled = () => {},
  onCancelRefused = () => {},
}: ActivityCardProps) {
  const [notice, setNotice] = useState<string | null>(null);
  const view = participationView(activity, availability, myRegistration, isParticipant, now);
  const window_ =
    availability.status === "ready"
      ? availability.data
      : {
          registrationOpensAt: activity.registrationOpensAt,
          registrationClosesAt: activity.registrationClosesAt,
        };

  return (
    <article
      aria-label={activity.title}
      className="flex flex-col gap-2 rounded-lg border border-default-200 p-4"
    >
      <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
        <h3 className="text-lg font-medium">{activity.title}</h3>
        <span className="text-sm">
          {isFree(activity.price) ? "Gratuita" : formatPrice(activity.price)}
        </span>
      </div>
      <p className="text-sm">{formatPeriod(activity.startsAt, activity.endsAt)}</p>
      {view.kind !== "ended" && (
        <p className="text-sm">
          Inscrições de {formatDateTime(window_.registrationOpensAt)} até{" "}
          {formatDateTime(window_.registrationClosesAt)}
        </p>
      )}
      {availability.status === "ready" && view.kind !== "ended" && (
        <p className="text-sm">
          {freeSeats(availability.data)} de {availability.data.capacity} vagas livres
        </p>
      )}
      <div className="flex flex-wrap items-center gap-2">
        <Situation view={view} onReloadAvailability={onReloadAvailability} />
        {view.kind === "registered" &&
          myRegistration &&
          canCancel(myRegistration, activity, now) && (
            <CancelDialog
              registration={myRegistration}
              activityTitle={activity.title}
              paid={!isFree(activity.price)}
              onCancelled={onCancelled}
              onRefusal={onCancelRefused}
            />
          )}
        {"action" in view && view.action && (
          <RegisterDialog
            activityId={activity.activityId}
            title={activity.title}
            mode={view.action}
            price={activity.price}
            onRegistered={(registration) => {
              setNotice(null);
              onRegistered(registration);
            }}
            onRefused={(message) => {
              setNotice(message);
              onRefused();
            }}
          />
        )}
      </div>
      {view.kind === "registered" && <PaymentInfo view={payment} onRetry={onRetryPayment} />}
      {notice && (
        <p className="text-sm text-danger" role="alert">
          {notice}
        </p>
      )}
    </article>
  );
}

function Situation({
  view,
  onReloadAvailability,
}: {
  view: ReturnType<typeof participationView>;
  onReloadAvailability: () => void;
}) {
  switch (view.kind) {
    case "ended":
      return <span className="text-sm">Atividade encerrada</span>;
    case "registered":
      return <RegistrationStatusChip status={view.status} />;
    case "loading":
      return <span className="text-sm">Carregando disponibilidade…</span>;
    case "pending":
      return (
        <>
          <span className="text-sm">Disponibilidade em atualização</span>
          <Button size="sm" variant="secondary" onPress={onReloadAvailability}>
            Recarregar
          </Button>
        </>
      );
    case "unavailable":
      return (
        <>
          <span className="text-sm">Disponibilidade indisponível no momento</span>
          <Button size="sm" variant="secondary" onPress={onReloadAvailability}>
            Tentar de novo
          </Button>
        </>
      );
    case "notOpen":
      return <span className="text-sm">Inscrições abrem em {formatDateTime(view.opensAt)}</span>;
    case "closed":
      return <span className="text-sm">Inscrições encerradas</span>;
    case "register":
      return null;
    case "waitlist":
      return <span className="text-sm">Lotada — lista de espera aberta</span>;
    case "full":
      return <span className="text-sm font-medium">Lotada</span>;
  }
}
