package eventhub.registrations.replica;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import eventhub.registrations.outbox.OutboxWriter;
import eventhub.registrations.waitlist.WaitlistPromotion;

/**
 * Réplica local da atividade (ADR-009), alimentada por `activity.published.v1` e `activity.updated.v1`.
 * O upsert é uma instrução só: aplica o evento se a versão for maior, preserva a ocupação e calcula a
 * capacidade efetiva como o maior valor entre a pedida e a ocupação (ADR-007). Um aumento promove da lista de espera
 * na mesma transação (S3).
 * ponytail: linha quente por atividade; particionar o contador se a carga pedir.
 */
@Component
public class ActivityReplica {

    private static final Logger log = LoggerFactory.getLogger(ActivityReplica.class);

    public enum Outcome { APPLIED, CONFLICT, DISCARDED }

    public record ActivityState(UUID activityId, UUID eventId, UUID organizationId, int capacity, BigDecimal price,
                                Instant startsAt, Instant endsAt, Instant registrationOpensAt,
                                Instant registrationClosesAt, boolean waitlistEnabled) {
    }

    private record Applied(int capacity, int requestedCapacity, int reserved) {
    }

    private final JdbcClient jdbc;
    private final OutboxWriter outbox;
    private final WaitlistPromotion promotion;

    ActivityReplica(JdbcClient jdbc, OutboxWriter outbox, WaitlistPromotion promotion) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.promotion = promotion;
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    @Transactional
    public Outcome apply(ActivityState s, long version) {
        var applied = jdbc.sql("""
                INSERT INTO activity_capacity AS a (activity_id, event_id, organization_id, requested_capacity, capacity,
                    reserved, price, starts_at, ends_at, registration_opens_at, registration_closes_at,
                    waitlist_enabled, version, updated_at)
                VALUES (:activityId, :eventId, :organizationId, :capacity, :capacity, 0, :price, :startsAt, :endsAt,
                    :opensAt, :closesAt, :waitlist, :version, now())
                ON CONFLICT (activity_id) DO UPDATE SET
                    event_id = EXCLUDED.event_id,
                    organization_id = EXCLUDED.organization_id,
                    requested_capacity = EXCLUDED.requested_capacity,
                    capacity = GREATEST(EXCLUDED.requested_capacity, a.reserved),
                    price = EXCLUDED.price,
                    starts_at = EXCLUDED.starts_at,
                    ends_at = EXCLUDED.ends_at,
                    registration_opens_at = EXCLUDED.registration_opens_at,
                    registration_closes_at = EXCLUDED.registration_closes_at,
                    waitlist_enabled = EXCLUDED.waitlist_enabled,
                    version = EXCLUDED.version,
                    updated_at = now()
                WHERE a.version < EXCLUDED.version
                RETURNING capacity, requested_capacity, reserved
                """)
                .param("activityId", s.activityId())
                .param("eventId", s.eventId())
                .param("organizationId", s.organizationId())
                .param("capacity", s.capacity())
                .param("price", s.price())
                .param("startsAt", utc(s.startsAt()))
                .param("endsAt", utc(s.endsAt()))
                .param("opensAt", utc(s.registrationOpensAt()))
                .param("closesAt", utc(s.registrationClosesAt()))
                .param("waitlist", s.waitlistEnabled())
                .param("version", version)
                .query((rs, n) -> new Applied(rs.getInt("capacity"), rs.getInt("requested_capacity"), rs.getInt("reserved")))
                .optional();
        if (applied.isEmpty()) {
            log.info("Evento de atividade descartado (versão antiga ou repetida): activityId={} version={}",
                    s.activityId(), version);
            return Outcome.DISCARDED;
        }
        var row = applied.get();
        if (row.capacity() == row.requestedCapacity()) {
            // a capacidade efetiva já foi recalculada: as vagas novas livres vão para a fila, na mesma transação
            promotion.promote(s.activityId());
            return Outcome.APPLIED;
        }
        log.warn("Conflito de capacidade: activityId={} pedida={} aplicada={} reservadas={}", s.activityId(),
                row.requestedCapacity(), row.capacity(), row.reserved());
        var payload = new LinkedHashMap<String, Object>();
        payload.put("activityId", s.activityId().toString());
        payload.put("requestedCapacity", row.requestedCapacity());
        payload.put("appliedCapacity", row.capacity());
        payload.put("reserved", row.reserved());
        outbox.write("activity.capacity-conflict.v1", s.activityId().toString(), version, payload);
        return Outcome.CONFLICT;
    }
}
