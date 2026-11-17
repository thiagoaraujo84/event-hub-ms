package eventhub.registrations.registration;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class RegistrationRepository {

    /** O que a decisão de inscrição precisa da réplica da atividade. */
    record ActivityRow(UUID activityId, BigDecimal price, Instant registrationOpensAt, Instant registrationClosesAt) {
    }

    /** O que a decisão precisa da atividade bloqueada. */
    record LockedActivity(Instant startsAt, boolean waitlistEnabled) {
    }

    /** A inscrição relida sob bloqueio, com a última `aggregateVersion` emitida. */
    record LockedRegistration(Registration registration, long version) {
    }

    /** O que a expiração e a recusa precisam da inscrição bloqueada (S5); `expiresAt` mesmo fora de PENDING_PAYMENT. */
    record Settling(UUID activityId, UUID participantId, RegistrationStatus status, Instant expiresAt, long version,
                    UUID correlationId) {
    }

    /** O prazo fica gravado depois de PENDING_PAYMENT (histórico), mas só é mostrado nele. */
    private static final RowMapper<Registration> MAPPER = (rs, n) -> {
        var status = RegistrationStatus.valueOf(rs.getString("status"));
        var expiresAt = rs.getObject("expires_at", OffsetDateTime.class);
        return new Registration(rs.getObject("id", UUID.class), rs.getObject("activity_id", UUID.class), status,
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                status == RegistrationStatus.PENDING_PAYMENT && expiresAt != null ? expiresAt.toInstant() : null);
    };

    private final JdbcClient jdbc;

    RegistrationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<ActivityRow> findActivity(UUID activityId) {
        return jdbc.sql("""
                SELECT activity_id, price, registration_opens_at, registration_closes_at
                FROM activity_capacity WHERE activity_id = :id
                """)
                .param("id", activityId)
                .query((rs, n) -> new ActivityRow(rs.getObject("activity_id", UUID.class), rs.getBigDecimal("price"),
                        rs.getObject("registration_opens_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("registration_closes_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    Optional<Registration> findByKey(UUID participantId, String idempotencyKey) {
        return jdbc.sql("""
                SELECT id, activity_id, status, created_at, expires_at FROM registration
                WHERE participant_id = :participant AND idempotency_key = :key
                """)
                .param("participant", participantId).param("key", idempotencyKey)
                .query(MAPPER).optional();
    }

    /**
     * Insere a inscrição confirmada (versão 2: criada = 1, confirmada = 2). Devolve vazio se a chave do participante já
     * existe (pedido repetido, inclusive concorrente: espera a transação do primeiro). A violação do índice parcial de
     * uma inscrição ativa por atividade sobe como DuplicateKeyException.
     */
    Optional<Instant> insertConfirmed(UUID id, UUID activityId, UUID participantId, String idempotencyKey,
                                      UUID correlationId) {
        return jdbc.sql("""
                INSERT INTO registration (id, activity_id, participant_id, idempotency_key, status, version, correlation_id)
                VALUES (:id, :activity, :participant, :key, 'CONFIRMED', 2, :correlation)
                ON CONFLICT (participant_id, idempotency_key) DO NOTHING
                RETURNING created_at
                """)
                .param("id", id).param("activity", activityId).param("participant", participantId)
                .param("key", idempotencyKey).param("correlation", correlationId)
                .query((rs, n) -> rs.getObject("created_at", OffsetDateTime.class).toInstant())
                .optional();
    }

    /** Reserva uma vaga de forma atômica (ADR-007); false se não há vaga. */
    boolean reserve(UUID activityId) {
        return jdbc.sql("UPDATE activity_capacity SET reserved = reserved + 1 WHERE activity_id = :id AND reserved < capacity")
                .param("id", activityId).update() == 1;
    }

    /**
     * Bloqueia a linha da atividade: o ponto único de serialização de vagas e fila (research R1). `FOR NO KEY UPDATE`
     * não conflita com o `KEY SHARE` que o INSERT em registration toma pela chave estrangeira.
     * ponytail: linha quente por atividade (ADR-007); particionar o contador se a carga pedir.
     */
    LockedActivity lockActivity(UUID activityId) {
        return jdbc.sql("SELECT starts_at, waitlist_enabled FROM activity_capacity WHERE activity_id = :id FOR NO KEY UPDATE")
                .param("id", activityId)
                .query((rs, n) -> new LockedActivity(rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                        rs.getBoolean("waitlist_enabled")))
                .single();
    }

    /** Relê a inscrição com bloqueio; só depois do bloqueio da atividade. */
    LockedRegistration lockRegistration(UUID id) {
        return jdbc.sql("SELECT id, activity_id, status, created_at, expires_at, version FROM registration WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new LockedRegistration(MAPPER.mapRow(rs, n), rs.getLong("version")))
                .single();
    }

    /** A inscrição recém-inserida vira WAITLISTED (versão 1: só `created`), no fim da fila; sob o bloqueio da atividade. */
    void markWaitlisted(UUID id) {
        jdbc.sql("""
                UPDATE registration SET status = 'WAITLISTED', waitlist_seq = nextval('registration_waitlist_seq'),
                    version = 1, updated_at = now()
                WHERE id = :id
                """)
                .param("id", id).update();
    }

    /**
     * A inscrição recém-inserida vira PENDING_PAYMENT (versão 1: só `created`), com o prazo da reserva paga; a vaga já
     * foi reservada na mesma transação (FR-002).
     */
    void markPendingPayment(UUID id, Instant expiresAt) {
        jdbc.sql("""
                UPDATE registration SET status = 'PENDING_PAYMENT', expires_at = :e, version = 1, updated_at = now()
                WHERE id = :id
                """)
                .param("e", java.sql.Timestamp.from(expiresAt)).param("id", id).update();
    }

    /** Leva a um estado terminal (CANCELLED, EXPIRED, PAYMENT_REJECTED); devolve a nova versão. */
    long markStatus(UUID id, RegistrationStatus status) {
        return jdbc.sql("""
                UPDATE registration SET status = :status, waitlist_seq = NULL, version = version + 1, updated_at = now()
                WHERE id = :id RETURNING version
                """)
                .param("status", status.name()).param("id", id).query(Long.class).single();
    }

    /**
     * Inscrições pagas com o prazo vencido, as mais antigas primeiro, sem as `excluded`; sem bloqueio (o job relê cada
     * uma bloqueada).
     */
    List<UUID> findExpired(Instant now, int limit, Collection<UUID> excluded) {
        return jdbc.sql("""
                SELECT id FROM registration WHERE status = 'PENDING_PAYMENT' AND expires_at <= :now
                AND id <> ALL(:excluded) ORDER BY expires_at, id LIMIT :limit
                """)
                .param("now", java.sql.Timestamp.from(now)).param("excluded", excluded.toArray(UUID[]::new))
                .param("limit", limit).query(UUID.class).list();
    }

    /** A atividade da inscrição, lida sem bloqueio só para bloquear a atividade primeiro (research R1 da S3). */
    Optional<UUID> activityOf(UUID id) {
        return jdbc.sql("SELECT activity_id FROM registration WHERE id = :id").param("id", id).query(UUID.class)
                .optional();
    }

    /** Relê a inscrição com bloqueio para a expiração ou a recusa; só depois do bloqueio da atividade. */
    Settling lockForSettling(UUID id) {
        return jdbc.sql("""
                SELECT activity_id, participant_id, status, expires_at, version, correlation_id FROM registration
                WHERE id = :id FOR UPDATE
                """)
                .param("id", id)
                .query((rs, n) -> {
                    var expiresAt = rs.getObject("expires_at", OffsetDateTime.class);
                    return new Settling(rs.getObject("activity_id", UUID.class),
                            rs.getObject("participant_id", UUID.class), RegistrationStatus.valueOf(rs.getString("status")),
                            expiresAt == null ? null : expiresAt.toInstant(), rs.getLong("version"),
                            rs.getObject("correlation_id", UUID.class));
                })
                .single();
    }

    /** Libera a vaga e recalcula a capacidade efetiva a partir da pedida (no SET, `reserved` é o valor antigo). */
    void releaseSeat(UUID activityId) {
        jdbc.sql("""
                UPDATE activity_capacity SET reserved = reserved - 1, capacity = GREATEST(requested_capacity, reserved - 1),
                    updated_at = now()
                WHERE activity_id = :id
                """)
                .param("id", activityId).update();
    }

    Optional<Registration> findOwned(UUID id, UUID participantId) {
        return jdbc.sql("SELECT id, activity_id, status, created_at, expires_at FROM registration WHERE id = :id AND participant_id = :participant")
                .param("id", id).param("participant", participantId).query(MAPPER).optional();
    }

    List<Registration> listByParticipant(UUID participantId) {
        return jdbc.sql("SELECT id, activity_id, status, created_at, expires_at FROM registration WHERE participant_id = :participant ORDER BY created_at DESC")
                .param("participant", participantId).query(MAPPER).list();
    }
}
