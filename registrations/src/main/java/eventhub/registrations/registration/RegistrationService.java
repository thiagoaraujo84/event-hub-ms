package eventhub.registrations.registration;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import eventhub.common.outbox.OutboxWriter;
import eventhub.common.web.ProblemException;
import eventhub.registrations.waitlist.WaitlistPromotion;

/**
 * Inscrição com reserva atômica (ADR-007), lista de espera e cancelamento. Uma transação por comando: replay da chave,
 * checagens de estado, inserção, reserva ou fila e eventos. Qualquer recusa depois da inserção desfaz tudo. A paga
 * reserva a vaga em PENDING_PAYMENT, com prazo, e pede a cobrança a Pagamentos (RF07, RN02); só o pagamento aprovado a
 * confirma (`PaymentResults`).
 */
@Service
public class RegistrationService {

    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);

    private final RegistrationRepository repository;
    private final OutboxWriter outbox;
    private final Clock clock;
    private final WaitlistPromotion promotion;
    private final Duration ttl;

    RegistrationService(RegistrationRepository repository, OutboxWriter outbox, Clock clock,
                        WaitlistPromotion promotion, @Value("${eventhub.registration.ttl}") Duration ttl) {
        this.repository = repository;
        this.outbox = outbox;
        this.clock = clock;
        this.promotion = promotion;
        this.ttl = ttl;
    }

    @Transactional
    public Registration create(UUID participantId, String idempotencyKey, UUID activityId) {
        var existing = repository.findByKey(participantId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), activityId);
        }
        var activity = repository.findActivity(activityId).orElseThrow(ProblemException::notFound);
        switch (RegistrationWindow.at(clock.instant(), activity.registrationOpensAt(), activity.registrationClosesAt())) {
            case NOT_OPEN -> throw refuse(HttpStatus.UNPROCESSABLE_CONTENT, "registration-not-open",
                    "As inscrições ainda não abriram");
            case CLOSED -> throw refuse(HttpStatus.UNPROCESSABLE_CONTENT, "registration-closed",
                    "As inscrições já encerraram");
            case OPEN -> { }
        }

        var id = UUID.randomUUID();
        MDC.put("registrationId", id.toString());
        try {
            var correlationId = UUID.fromString(MDC.get("correlationId"));
            java.util.Optional<java.time.Instant> createdAt;
            try {
                createdAt = repository.insertConfirmed(id, activityId, participantId, idempotencyKey, correlationId);
            } catch (DuplicateKeyException e) {
                throw refuse(HttpStatus.CONFLICT, "already-registered", "O participante já tem inscrição ativa na atividade");
            }
            if (createdAt.isEmpty()) {
                // pedido concorrente com a mesma chave que acabou de confirmar
                return replay(repository.findByKey(participantId, idempotencyKey).orElseThrow(), activityId);
            }
            if (!repository.reserve(activityId)) {
                // sem vaga no caminho rápido: decidir sob o bloqueio da atividade, que pode ter liberado vaga (research R1)
                var locked = repository.lockActivity(activityId);
                if (!repository.reserve(activityId)) {
                    if (!locked.waitlistEnabled()) {
                        throw refuse(HttpStatus.CONFLICT, "activity-full", "A atividade não tem vagas");
                    }
                    repository.markWaitlisted(id);
                    var created = event(id, activityId, participantId);
                    created.put("status", RegistrationStatus.WAITLISTED.name());
                    outbox.write("registration.created.v1", id.toString(), 1, created);
                    log.info("Inscrição na lista de espera: activityId={}", activityId);
                    return new Registration(id, activityId, RegistrationStatus.WAITLISTED, createdAt.get());
                }
            }
            if (activity.price().signum() > 0) {
                // com a vaga reservada: PENDING_PAYMENT com prazo e o pedido de cobrança, sem confirmação (FR-002, FR-003)
                var expiresAt = PaidReservation.deadline(clock.instant(), ttl, activity.registrationClosesAt());
                repository.markPendingPayment(id, expiresAt);
                var created = event(id, activityId, participantId);
                created.put("status", RegistrationStatus.PENDING_PAYMENT.name());
                outbox.write("registration.created.v1", id.toString(), 1, created);
                outbox.write("payment.requested.v1", id.toString(), 1,
                        PaidReservation.paymentRequested(id, participantId, activity.price(), expiresAt));
                log.info("Inscrição paga reservada, aguardando pagamento: activityId={} expiresAt={}", activityId, expiresAt);
                return new Registration(id, activityId, RegistrationStatus.PENDING_PAYMENT, createdAt.get(), expiresAt);
            }
            var created = event(id, activityId, participantId);
            created.put("status", RegistrationStatus.CONFIRMED.name());
            outbox.write("registration.created.v1", id.toString(), 1, created);
            outbox.write("registration.confirmed.v1", id.toString(), 2, event(id, activityId, participantId));
            log.info("Inscrição confirmada: activityId={}", activityId);
            return new Registration(id, activityId, RegistrationStatus.CONFIRMED, createdAt.get());
        } finally {
            MDC.remove("registrationId");
        }
    }

    /**
     * Cancelamento pelo dono (research R5). Ordem de bloqueios do research R1: a inscrição é lida sem bloqueio só para
     * achar a atividade; a linha da atividade é bloqueada primeiro e a inscrição relida com bloqueio depois.
     */
    @Transactional
    public Registration cancel(UUID participantId, UUID registrationId) {
        MDC.put("registrationId", registrationId.toString());
        try {
            var owned = repository.findOwned(registrationId, participantId).orElseThrow(ProblemException::notFound);
            var activity = repository.lockActivity(owned.activityId());
            var current = repository.lockRegistration(registrationId).registration();
            if (current.status() == RegistrationStatus.CANCELLED) {
                log.info("Cancelamento repetido: nada a fazer");
                return current;
            }
            if (current.status() == RegistrationStatus.EXPIRED || current.status() == RegistrationStatus.PAYMENT_REJECTED) {
                // estados terminais (PRD §8.1, FR-023 da S5)
                throw refuse(HttpStatus.CONFLICT, "registration-not-cancellable",
                        "A inscrição já expirou ou teve o pagamento recusado e não pode ser cancelada");
            }
            if (!clock.instant().isBefore(activity.startsAt())) {
                throw new ProblemException(HttpStatus.UNPROCESSABLE_CONTENT, "cancellation-closed",
                        "A atividade já começou; o cancelamento não é mais permitido");
            }
            var version = repository.markStatus(registrationId, RegistrationStatus.CANCELLED);
            var cancelled = event(registrationId, current.activityId(), participantId);
            cancelled.put("reason", "PARTICIPANT_REQUEST");
            // o cancelamento é a causa: o evento dele vem antes dos da promoção na outbox
            outbox.write("registration.cancelled.v1", registrationId.toString(), version, cancelled);
            log.info("Inscrição cancelada: activityId={}", current.activityId());
            // os estados que ocupam vaga (PRD §8.1): liberar e promover na mesma transação (FR-009)
            if (current.status() == RegistrationStatus.CONFIRMED || current.status() == RegistrationStatus.PENDING_PAYMENT) {
                repository.releaseSeat(current.activityId());
                promotion.promote(current.activityId());
            }
            return new Registration(registrationId, current.activityId(), RegistrationStatus.CANCELLED,
                    current.createdAt());
        } finally {
            MDC.remove("registrationId");
        }
    }

    private Registration replay(Registration existing, UUID activityId) {
        if (!existing.activityId().equals(activityId)) {
            throw refuse(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reuse",
                    "Idempotency-Key já usada com outra atividade");
        }
        log.info("Pedido repetido: devolvida a inscrição original registrationId={}", existing.id());
        return existing;
    }

    private static ProblemException refuse(HttpStatus status, String type, String detail) {
        log.info("Inscrição recusada: type={}", type);
        return new ProblemException(status, type, detail);
    }

    private static LinkedHashMap<String, Object> event(UUID id, UUID activityId, UUID participantId) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", id.toString());
        payload.put("activityId", activityId.toString());
        payload.put("participantId", participantId.toString());
        return payload;
    }
}
