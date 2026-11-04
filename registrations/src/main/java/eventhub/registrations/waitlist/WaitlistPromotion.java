package eventhub.registrations.waitlist;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import eventhub.registrations.outbox.OutboxWriter;

/**
 * Promove da lista de espera, em FIFO, tantas inscrições quantas as vagas livres da atividade (research R3). Roda na
 * transação de quem liberou a vaga ou aumentou a capacidade, com a linha da atividade bloqueada (o bloqueio é tomado de
 * novo aqui; na mesma transação, não espera). Age como o próprio serviço: nenhum dado de quem chamou, só o
 * `correlationId` já no MDC.
 * ponytail: só a promoção gratuita a CONFIRMED; a S4 acrescenta o ramo pago (PENDING_PAYMENT e payment.requested).
 */
@Component
public class WaitlistPromotion {

    private static final Logger log = LoggerFactory.getLogger(WaitlistPromotion.class);

    private record Seats(int free, Instant startsAt) {
    }

    private record Waiting(UUID id, UUID participantId, long version) {
    }

    private final JdbcClient jdbc;
    private final OutboxWriter outbox;
    private final Clock clock;

    WaitlistPromotion(JdbcClient jdbc, OutboxWriter outbox, Clock clock) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** Devolve os ids promovidos, na ordem da fila. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> promote(UUID activityId) {
        var seats = jdbc.sql("""
                SELECT capacity - reserved AS free, starts_at FROM activity_capacity WHERE activity_id = :id
                FOR NO KEY UPDATE
                """)
                .param("id", activityId)
                .query((rs, n) -> new Seats(rs.getInt("free"), rs.getObject("starts_at", OffsetDateTime.class).toInstant()))
                .single();
        if (seats.free() <= 0 || !clock.instant().isBefore(seats.startsAt())) {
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
        jdbc.sql("""
                UPDATE registration SET status = 'CONFIRMED', waitlist_seq = NULL, version = version + 2, updated_at = now()
                WHERE id IN (:ids)
                """)
                .param("ids", ids).update();
        jdbc.sql("UPDATE activity_capacity SET reserved = reserved + :k, updated_at = now() WHERE activity_id = :id")
                .param("k", ids.size()).param("id", activityId).update();

        var caller = MDC.get("registrationId");
        try {
            for (var w : waiting) {
                MDC.put("registrationId", w.id().toString());
                var promoted = payload(w, activityId);
                promoted.put("status", "CONFIRMED");
                outbox.write("registration.promoted.v1", w.id().toString(), w.version() + 1, promoted);
                outbox.write("registration.confirmed.v1", w.id().toString(), w.version() + 2, payload(w, activityId));
                log.info("Promovida da lista de espera: activityId={}", activityId);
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

    private static LinkedHashMap<String, Object> payload(Waiting w, UUID activityId) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", w.id().toString());
        payload.put("activityId", activityId.toString());
        payload.put("participantId", w.participantId().toString());
        return payload;
    }
}
