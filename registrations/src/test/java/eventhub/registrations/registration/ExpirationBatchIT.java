package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/**
 * Lote de expiração de uma inscrição só: uma inscrição que sempre falha, a mais antiga, não pode ocupar o lote e
 * impedir as demais de expirar na mesma execução. Contexto próprio, com `expiration-batch=1`.
 */
class ExpirationBatchIT extends IntegrationTestBase {

    @DynamicPropertySource
    static void batchOfOne(DynamicPropertyRegistry registry) {
        registry.add("eventhub.registration.expiration-batch", () -> 1);
    }

    @Autowired
    private ExpirationJob job;

    @AfterEach
    void dropFailureTrigger() {
        jdbc.sql("DROP TRIGGER IF EXISTS fail_one_expiry ON registration").update();
        jdbc.sql("DROP FUNCTION IF EXISTS fail_one_expiry()").update();
    }

    private UUID registered(String token, UUID activity) {
        var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        return UUID.fromString(res.json().get("id").asString());
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM registration WHERE id = ?").param(id).query(String.class).single();
    }

    @Test
    void aFailingOldestRegistrationDoesNotHoldTheWholeBatch() {
        var activity = replicateActivity(2, "50.00");
        var failing = registered(token("participant"), activity);
        var other = registered(Participants.token(0), activity);
        jdbc.sql("""
                CREATE FUNCTION fail_one_expiry() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.id = '%s' AND NEW.status = 'EXPIRED' THEN RAISE EXCEPTION 'falha de teste'; END IF;
                    RETURN NEW;
                END $$
                """.formatted(failing)).update();
        jdbc.sql("CREATE TRIGGER fail_one_expiry BEFORE UPDATE ON registration FOR EACH ROW EXECUTE FUNCTION fail_one_expiry()")
                .update();

        clock.set(Instant.now().truncatedTo(ChronoUnit.MILLIS).plus(16, ChronoUnit.MINUTES));
        assertThat(job.expireDue()).isEqualTo(1);

        assertThat(status(failing)).isEqualTo("PENDING_PAYMENT");
        assertThat(status(other)).isEqualTo("EXPIRED");
    }
}
