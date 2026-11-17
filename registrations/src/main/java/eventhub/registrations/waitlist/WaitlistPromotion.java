package eventhub.registrations.waitlist;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import eventhub.common.outbox.OutboxWriter;
import eventhub.registrations.registration.PaidReservation;

/**
 * Promove da lista de espera, em FIFO, tantas inscrições quantas as vagas livres da atividade (research R3 da S3). Roda
 * na transação de quem liberou a vaga ou aumentou a capacidade, com a linha da atividade bloqueada (o bloqueio é tomado
 * de novo aqui; na mesma transação, não espera). Age como o próprio serviço: nenhum dado de quem chamou, só o
 * `correlationId` já no MDC. A promoção segue o preço atual da atividade (FR-010): gratuita vai a CONFIRMED; paga vai a
 * PENDING_PAYMENT, com prazo novo e pedido de cobrança, e não acontece a partir do encerramento da janela, porque o
 * prazo já teria passado (FR-013): a vaga fica livre, a única exceção ao invariante da fila antes do início.
 */
@Component
public class WaitlistPromotion {

    private static final Logger log = LoggerFactory.getLogger(WaitlistPromotion.class);

    private record Seats(int free, Instant startsAt, BigDecimal price, Instant registrationClosesAt) {
    }

    private record Waiting(UUID id, UUID participantId, long version) {
    }

    private final JdbcClient jdbc;
    private final OutboxWriter outbox;
    private final Clock clock;
    private final Duration ttl;

    WaitlistPromotion(JdbcClient jdbc, OutboxWriter outbox, Clock clock,
                      @Value("${eventhub.registration.ttl}") Duration ttl) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.clock = clock;
        this.ttl = ttl;
    }

    /** Devolve os ids promovidos, na ordem da fila. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> promote(UUID activityId) {
        var seats = jdbc.sql("""
                SELECT capacity - reserved AS free, starts_at, price, registration_closes_at FROM activity_capacity
                WHERE activity_id = :id FOR NO KEY UPDATE
                """)
                .param("id", activityId)
                .query((rs, n) -> new Seats(rs.getInt("free"), rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                        rs.getBigDecimal("price"), rs.getObject("registration_closes_at", OffsetDateTime.class).toInstant()))
                .single();
        var now = clock.instant();
        if (seats.free() <= 0 || !now.isBefore(seats.startsAt())) {
            return List.of();
        }
        var paid = seats.price().signum() > 0;
        if (paid && !now.isBefore(seats.registrationClosesAt())) {
            log.info("Promoção paga suspensa: janela de inscrição encerrada, vaga livre activityId={}", activityId);
            return List.of();
        }
        var waiting = jdbc.sql("""
                SELECT id, participant_id, version FROM registration
                WHERE activity_id = :id AND status = 'WAITLISTED' ORDER BY waitlist_seq LIMIT :n
                """)
                .param("id", activityId).param("n", seats.free())
                .query((rs, n) -> new Waiting(rs.getObject("id", UUID.class), rs.getObject("participant_id", UUID.class),
                        rs.getLong("version")))
                .list();
        if (waiting.isEmpty()) {
            return List.of();
        }
        var ids = waiting.stream().map(Waiting::id).toList();
        var expiresAt = paid ? PaidReservation.deadline(now, ttl, seats.registrationClosesAt()) : null;
        if (paid) {
            jdbc.sql("""
                    UPDATE registration SET status = 'PENDING_PAYMENT', waitlist_seq = NULL, expires_at = :e,
                        version = version + 1, correlation_id = COALESCE(:correlation, correlation_id), updated_at = now()
                    WHERE id IN (:ids)
                    """)
                    .param("e", java.sql.Timestamp.from(expiresAt)).param("correlation", causeCorrelation())
                    .param("ids", ids).update();
        } else {
            jdbc.sql("""
                    UPDATE registration SET status = 'CONFIRMED', waitlist_seq = NULL, version = version + 2,
                        correlation_id = COALESCE(:correlation, correlation_id), updated_at = now()
                    WHERE id IN (:ids)
                    """)
                    .param("correlation", causeCorrelation()).param("ids", ids).update();
        }
        jdbc.sql("UPDATE activity_capacity SET reserved = reserved + :k, updated_at = now() WHERE activity_id = :id")
                .param("k", ids.size()).param("id", activityId).update();

        var caller = MDC.get("registrationId");
        try {
            for (var w : waiting) {
                MDC.put("registrationId", w.id().toString());
                var promoted = payload(w, activityId);
                if (paid) {
                    promoted.put("status", "PENDING_PAYMENT");
                    outbox.write("registration.promoted.v1", w.id().toString(), w.version() + 1, promoted);
                    outbox.write("payment.requested.v1", w.id().toString(), w.version() + 1,
                            PaidReservation.paymentRequested(w.id(), w.participantId(), seats.price(), expiresAt));
                    log.info("Promovida da lista de espera para pagamento: activityId={} expiresAt={}", activityId,
                            expiresAt);
                } else {
                    promoted.put("status", "CONFIRMED");
                    outbox.write("registration.promoted.v1", w.id().toString(), w.version() + 1, promoted);
                    outbox.write("registration.confirmed.v1", w.id().toString(), w.version() + 2, payload(w, activityId));
                    log.info("Promovida da lista de espera: activityId={}", activityId);
                }
            }
        } finally {
            if (caller == null) {
                MDC.remove("registrationId");
            } else {
                MDC.put("registrationId", caller);
            }
        }
        return ids;
    }

    /** O `correlationId` da causa da promoção, guardado na promovida para o job de expiração (R2 da S5). */
    private static UUID causeCorrelation() {
        var correlation = MDC.get("correlationId");
        return correlation == null ? null : UUID.fromString(correlation);
    }

    private static LinkedHashMap<String, Object> payload(Waiting w, UUID activityId) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", w.id().toString());
        payload.put("activityId", activityId.toString());
        payload.put("participantId", w.participantId().toString());
        return payload;
    }
}
