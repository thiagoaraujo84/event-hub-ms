package eventhub.registrations.registration;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import eventhub.common.outbox.OutboxWriter;

/**
 * Resultado da Saga de pagamento (ADR-005, FR-006 a FR-008): `payment.approved.v1` confirma a inscrição PENDING_PAYMENT
 * dentro do prazo, sem mudar a ocupação. Bloqueia só a linha da inscrição (não mexe em vagas); o cancelamento bloqueia a
 * atividade e depois a inscrição, então não há ciclo, e quem bloqueia a inscrição primeiro vence (R5).
 */
@Component
public class PaymentResults {

    private static final Logger log = LoggerFactory.getLogger(PaymentResults.class);

    private record Locked(UUID activityId, UUID participantId, RegistrationStatus status, Instant expiresAt,
                          long version) {
    }

    private final JdbcClient jdbc;
    private final OutboxWriter outbox;
    private final Clock clock;

    PaymentResults(JdbcClient jdbc, OutboxWriter outbox, Clock clock) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void approve(UUID registrationId, UUID paymentId) {
        // inscrição desconhecida não acontece em operação normal: a exceção leva ao retry e à DLQ (FR-007)
        var registration = jdbc.sql("""
                SELECT activity_id, participant_id, status, expires_at, version FROM registration WHERE id = :id FOR UPDATE
                """)
                .param("id", registrationId)
                .query((rs, n) -> new Locked(rs.getObject("activity_id", UUID.class),
                        rs.getObject("participant_id", UUID.class), RegistrationStatus.valueOf(rs.getString("status")),
                        expiresAt(rs.getObject("expires_at", OffsetDateTime.class)), rs.getLong("version")))
                .single();
        if (registration.status() != RegistrationStatus.PENDING_PAYMENT
                || !clock.instant().isBefore(registration.expiresAt())) {
            log.warn("late_payment_ignored: pagamento aprovado sem efeito registrationId={} paymentId={} status={}",
                    registrationId, paymentId, registration.status());
            return;
        }
        var version = registration.version() + 1;
        jdbc.sql("UPDATE registration SET status = 'CONFIRMED', version = :v, updated_at = now() WHERE id = :id")
                .param("v", version).param("id", registrationId).update();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", registrationId.toString());
        payload.put("activityId", registration.activityId().toString());
        payload.put("participantId", registration.participantId().toString());
        outbox.write("registration.confirmed.v1", registrationId.toString(), version, payload);
        log.info("Inscrição paga confirmada: paymentId={}", paymentId);
    }

    private static Instant expiresAt(OffsetDateTime value) {
        return value == null ? Instant.MIN : value.toInstant();
    }
}
