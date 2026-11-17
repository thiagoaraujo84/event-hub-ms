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
import eventhub.registrations.waitlist.WaitlistPromotion;

/**
 * Resultado da Saga de pagamento (ADR-005, FR-006 a FR-008; FR-005 e FR-006 da S5). `payment.approved.v1` confirma a
 * inscrição PENDING_PAYMENT dentro do prazo, sem mudar a ocupação, e bloqueia só a linha da inscrição.
 * `payment.rejected.v1` leva PENDING_PAYMENT a PAYMENT_REJECTED, liberando a vaga e promovendo a fila, e por isso bloqueia
 * a atividade e depois a inscrição, como o cancelamento e a expiração. Não há ciclo: quem bloqueia a inscrição primeiro
 * vence e os demais encontram outro estado (R5).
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
    private final RegistrationRepository repository;
    private final WaitlistPromotion promotion;

    PaymentResults(JdbcClient jdbc, OutboxWriter outbox, Clock clock, RegistrationRepository repository,
                   WaitlistPromotion promotion) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.clock = clock;
        this.repository = repository;
        this.promotion = promotion;
    }

    /**
     * Recusa, vencimento ou falha do pagamento, com qualquer motivo e mesmo depois do prazo. Sem evento de inscrição
     * (PRD §9); a versão cresce mesmo assim. Inscrição desconhecida sobe exceção, para o retry e a DLQ.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reject(UUID registrationId, UUID paymentId) {
        var activityId = repository.activityOf(registrationId)
                .orElseThrow(() -> new IllegalStateException("payment.rejected.v1 de inscrição desconhecida"));
        repository.lockActivity(activityId);
        var current = repository.lockForSettling(registrationId);
        if (current.status() != RegistrationStatus.PENDING_PAYMENT) {
            log.info("payment_rejected_ignored: recusa sem efeito registrationId={} paymentId={} status={}",
                    registrationId, paymentId, current.status());
            return;
        }
        repository.markStatus(registrationId, RegistrationStatus.PAYMENT_REJECTED);
        repository.releaseSeat(activityId);
        log.info("Inscrição com pagamento recusado: vaga liberada activityId={} paymentId={}", activityId, paymentId);
        promotion.promote(activityId);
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
