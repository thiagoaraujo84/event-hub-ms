package eventhub.registrations.replica;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import eventhub.registrations.support.IntegrationTestBase;

/** S4, data-model: a migração V4 guarda o prazo da reserva paga e o exige em PENDING_PAYMENT. */
class PaidRegistrationSchemaIT extends IntegrationTestBase {

    private void insert(UUID activityId, String status, boolean withExpiry) {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO registration (id, activity_id, participant_id, idempotency_key, status, version,
                    correlation_id, expires_at)
                VALUES (?, ?, ?, ?, ?, 1, ?, CASE WHEN ? THEN now() + interval '15 minutes' END)
                """).params(id, activityId, UUID.randomUUID(), "k-" + id, status, UUID.randomUUID(), withExpiry).update();
    }

    @Test
    void v4IsApplied() {
        assertThat(jdbc.sql("SELECT success FROM flyway_schema_history WHERE version = '4'")
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void pendingPaymentRequiresTheDeadline() {
        var activity = replicateActivity(5, "50.00");
        assertThatThrownBy(() -> insert(activity, "PENDING_PAYMENT", false))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("registration_pending_expires_ck");
        insert(activity, "PENDING_PAYMENT", true);
        insert(activity, "CONFIRMED", false);
    }
}
