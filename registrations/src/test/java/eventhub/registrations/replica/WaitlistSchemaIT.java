package eventhub.registrations.replica;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import eventhub.registrations.support.IntegrationTestBase;

/** S3, data-model: a migração V3 cria a ordem da fila e as regras que o banco garante sozinho. */
class WaitlistSchemaIT extends IntegrationTestBase {

    private UUID insert(UUID activityId, String status, Long waitlistSeq) {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO registration (id, activity_id, participant_id, idempotency_key, status, version,
                    correlation_id, waitlist_seq)
                VALUES (?, ?, ?, ?, ?, 1, ?, ?)
                """).params(id, activityId, UUID.randomUUID(), "k-" + id, status, UUID.randomUUID(), waitlistSeq)
                .update();
        return id;
    }

    @Test
    void v3IsAppliedAndTheSequenceExists() {
        assertThat(jdbc.sql("SELECT success FROM flyway_schema_history WHERE version = '3'")
                .query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM pg_class WHERE relkind = 'S' AND relname = 'registration_waitlist_seq'")
                .query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void waitlistSeqIsRequiredForWaitlistedAndForbiddenOtherwise() {
        var activity = replicateActivity(5, "0.00");
        assertThatThrownBy(() -> insert(activity, "WAITLISTED", null))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("registration_waitlist_seq_ck");
        assertThatThrownBy(() -> insert(activity, "CONFIRMED", 7L))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("registration_waitlist_seq_ck");
    }

    @Test
    void twoWaitlistedOfTheSameActivityCannotShareAPosition() {
        var activity = replicateActivity(5, "0.00");
        insert(activity, "WAITLISTED", 1L);
        assertThatThrownBy(() -> insert(activity, "WAITLISTED", 1L))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("registration_waitlist_fifo_uk");
    }

    @Test
    void leavingTheQueueClearsThePosition() {
        var activity = replicateActivity(5, "0.00");
        var id = insert(activity, "WAITLISTED", 1L);
        jdbc.sql("UPDATE registration SET status = 'CANCELLED', waitlist_seq = NULL WHERE id = ?").param(id).update();
        assertThat(jdbc.sql("SELECT waitlist_seq FROM registration WHERE id = ?").param(id)
                .query(Long.class).optional()).isEmpty();
    }
}
