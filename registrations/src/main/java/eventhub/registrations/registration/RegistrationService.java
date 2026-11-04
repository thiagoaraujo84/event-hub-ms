package eventhub.registrations.registration;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import eventhub.registrations.outbox.OutboxWriter;
import eventhub.registrations.web.ProblemException;

/**
 * Inscrição gratuita com reserva atômica (ADR-007). Uma transação: replay da chave, checagens de estado,
 * inserção, reserva e eventos. Qualquer recusa depois da inserção desfaz tudo (FR-007).
 */
@Service
public class RegistrationService {

    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);

    private final RegistrationRepository repository;
    private final OutboxWriter outbox;
    private final Clock clock;

    RegistrationService(RegistrationRepository repository, OutboxWriter outbox, Clock clock) {
        this.repository = repository;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public Registration create(UUID participantId, String idempotencyKey, UUID activityId) {
        var existing = repository.findByKey(participantId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), activityId);
        }
        var activity = repository.findActivity(activityId).orElseThrow(ProblemException::notFound);
        if (activity.price().signum() > 0) {
            throw refuse(HttpStatus.UNPROCESSABLE_CONTENT, "paid-activity-not-supported",
                    "Inscrição em atividade paga não é suportada");
        }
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
                throw refuse(HttpStatus.CONFLICT, "activity-full", "A atividade não tem vagas");
            }
            outbox.write("registration.created.v1", id.toString(), 1, event(id, activityId, participantId, true));
            outbox.write("registration.confirmed.v1", id.toString(), 2, event(id, activityId, participantId, false));
            log.info("Inscrição confirmada: activityId={}", activityId);
            return new Registration(id, activityId, RegistrationStatus.CONFIRMED, createdAt.get());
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

    private static LinkedHashMap<String, Object> event(UUID id, UUID activityId, UUID participantId, boolean withStatus) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", id.toString());
        payload.put("activityId", activityId.toString());
        payload.put("participantId", participantId.toString());
        if (withStatus) {
            payload.put("status", RegistrationStatus.CONFIRMED.name());
        }
        return payload;
    }
}
