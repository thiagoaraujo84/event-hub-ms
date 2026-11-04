package eventhub.registrations.registration;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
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

    private static final RowMapper<Registration> MAPPER = (rs, n) -> new Registration(
            rs.getObject("id", UUID.class), rs.getObject("activity_id", UUID.class),
            RegistrationStatus.valueOf(rs.getString("status")),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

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
                SELECT id, activity_id, status, created_at FROM registration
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

    Optional<Registration> findOwned(UUID id, UUID participantId) {
        return jdbc.sql("SELECT id, activity_id, status, created_at FROM registration WHERE id = :id AND participant_id = :participant")
                .param("id", id).param("participant", participantId).query(MAPPER).optional();
    }

    List<Registration> listByParticipant(UUID participantId) {
        return jdbc.sql("SELECT id, activity_id, status, created_at FROM registration WHERE participant_id = :participant ORDER BY created_at DESC")
                .param("participant", participantId).query(MAPPER).list();
    }
}
