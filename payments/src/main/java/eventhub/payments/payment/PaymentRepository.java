package eventhub.payments.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Consultas do pagamento (data-model, Pagamentos). A linha bloqueada serializa criação, cancelamento e webhook (R7). */
@Repository
public class PaymentRepository {

    public record Payment(UUID id, UUID registrationId, UUID participantId, BigDecimal amount, Instant expiresAt,
                          PaymentStatus status, String asaasPaymentId, String invoiceUrl, long version,
                          UUID correlationId, String failureReason, Instant chargeRemovedAt) {
    }

    private static final String COLUMNS = """
            id, registration_id, participant_id, amount, expires_at, status, asaas_payment_id, invoice_url, version,
            correlation_id, failure_reason, charge_removed_at""";

    private static final RowMapper<Payment> MAPPER = (rs, n) -> new Payment(rs.getObject("id", UUID.class),
            rs.getObject("registration_id", UUID.class), rs.getObject("participant_id", UUID.class),
            rs.getBigDecimal("amount"), instant(rs.getObject("expires_at", OffsetDateTime.class)),
            PaymentStatus.valueOf(rs.getString("status")), rs.getString("asaas_payment_id"),
            rs.getString("invoice_url"), rs.getLong("version"), rs.getObject("correlation_id", UUID.class),
            rs.getString("failure_reason"), instant(rs.getObject("charge_removed_at", OffsetDateTime.class)));

    private final JdbcClient jdbc;

    PaymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    /** Registra o pedido; nada se a inscrição já tem pagamento (um por inscrição, FR-014). */
    void insertPendingIfAbsent(UUID registrationId, UUID participantId, BigDecimal amount, Instant expiresAt,
                               UUID correlationId) {
        jdbc.sql("""
                INSERT INTO payment (id, registration_id, participant_id, amount, expires_at, status, version, correlation_id)
                VALUES (:id, :registration, :participant, :amount, :expiresAt, 'PENDING_CREATION', 1, :correlation)
                ON CONFLICT (registration_id) DO NOTHING
                """)
                .param("id", UUID.randomUUID()).param("registration", registrationId)
                .param("participant", participantId).param("amount", amount)
                .param("expiresAt", java.sql.Timestamp.from(expiresAt)).param("correlation", correlationId)
                .update();
    }

    /** Cancelamento de inscrição desconhecida (fora de ordem): fica um CANCELLED sem valor nem prazo. */
    boolean insertCancelledIfAbsent(UUID registrationId, UUID participantId, UUID correlationId) {
        return jdbc.sql("""
                INSERT INTO payment (id, registration_id, participant_id, status, version, correlation_id)
                VALUES (:id, :registration, :participant, 'CANCELLED', 1, :correlation)
                ON CONFLICT (registration_id) DO NOTHING
                """)
                .param("id", UUID.randomUUID()).param("registration", registrationId)
                .param("participant", participantId).param("correlation", correlationId)
                .update() == 1;
    }

    Payment lockByRegistration(UUID registrationId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment WHERE registration_id = :r FOR UPDATE")
                .param("r", registrationId).query(MAPPER).single();
    }

    public Optional<Payment> lockByAsaasPaymentId(String asaasPaymentId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment WHERE asaas_payment_id = :p FOR UPDATE")
                .param("p", asaasPaymentId).query(MAPPER).optional();
    }

    void markChargeCreated(UUID id, String asaasPaymentId, String invoiceUrl) {
        jdbc.sql("""
                UPDATE payment SET status = 'CHARGE_CREATED', asaas_payment_id = :p, invoice_url = :u, version = 2,
                    updated_at = now()
                WHERE id = :id
                """)
                .param("p", asaasPaymentId).param("u", invoiceUrl).param("id", id).update();
    }

    /** `chargeRemoved`: a cobrança foi removida no provedor agora (a consulta deixa de mostrar o link). */
    void markCancelled(UUID id, boolean chargeRemoved) {
        jdbc.sql("""
                UPDATE payment SET status = 'CANCELLED', version = version + 1, updated_at = now(),
                    charge_removed_at = CASE WHEN :removed THEN now() ELSE charge_removed_at END
                WHERE id = :id
                """)
                .param("removed", chargeRemoved).param("id", id).update();
    }

    /** REJECTED, EXPIRED ou FAILED com o motivo (data-model); devolve a nova versão. */
    public long markRejected(UUID id, PaymentStatus status, String reason, boolean chargeRemoved) {
        return jdbc.sql("""
                UPDATE payment SET status = :status, failure_reason = :reason, version = version + 1, updated_at = now(),
                    charge_removed_at = CASE WHEN :removed THEN now() ELSE charge_removed_at END
                WHERE id = :id RETURNING version
                """)
                .param("status", status.name()).param("reason", reason).param("removed", chargeRemoved)
                .param("id", id).query(Long.class).single();
    }

    /** Devolve a nova versão. */
    public long markApproved(UUID id) {
        return jdbc.sql("""
                UPDATE payment SET status = 'APPROVED', version = version + 1, updated_at = now() WHERE id = :id
                RETURNING version
                """).param("id", id).query(Long.class).single();
    }

    Optional<Payment> findForOwner(UUID registrationId, UUID participantId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment WHERE registration_id = :r AND participant_id = :sub")
                .param("r", registrationId).param("sub", participantId).query(MAPPER).optional();
    }
}
