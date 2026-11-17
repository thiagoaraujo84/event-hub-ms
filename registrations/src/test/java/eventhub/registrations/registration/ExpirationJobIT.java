package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** US1, T07 (FR-001, FR-002, FR-004): o job expira a reserva paga vencida, libera a vaga e promove a fila. */
@ExtendWith(OutputCaptureExtension.class)
class ExpirationJobIT extends IntegrationTestBase {

    @Autowired
    private ExpirationJob job;

    @AfterEach
    void dropFailureTrigger() {
        jdbc.sql("DROP TRIGGER IF EXISTS fail_one_expiry ON registration").update();
        jdbc.sql("DROP FUNCTION IF EXISTS fail_one_expiry()").update();
    }

    private UUID registered(String token, UUID activity, String expected, String... headers) {
        var allHeaders = new String[headers.length + 2];
        allHeaders[0] = "Idempotency-Key";
        allHeaders[1] = "k-" + UUID.randomUUID();
        System.arraycopy(headers, 0, allHeaders, 2, headers.length);
        var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}", allHeaders);
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        assertThat(res.json().get("status").asString()).isEqualTo(expected);
        return UUID.fromString(res.json().get("id").asString());
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM registration WHERE id = ?").param(id).query(String.class).single();
    }

    private long version(UUID id) {
        return jdbc.sql("SELECT version FROM registration WHERE id = ?").param(id).query(Long.class).single();
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    @Test
    void anOverduePendingPaymentExpiresFreesTheSeatAndRecordsTheEvent(CapturedOutput output) {
        var activity = replicateActivity(1, "50.00");
        var correlation = UUID.randomUUID().toString();
        var id = registered(token("participant"), activity, "PENDING_PAYMENT", "X-Correlation-Id", correlation);
        assertThat(reserved(activity)).isEqualTo(1);

        clock.set(now().plus(16, ChronoUnit.MINUTES));
        assertThat(job.expireDue()).isEqualTo(1);

        assertThat(status(id)).isEqualTo("EXPIRED");
        assertThat(reserved(activity)).isZero();
        assertThat(version(id)).isEqualTo(2);
        var expired = outboxEnvelopes("registration.expired.v1");
        assertThat(expired).hasSize(1);
        ContractValidators.assertValidEvent("registration.expired.v1", expired.get(0));
        assertThat(expired.get(0).get("aggregateId").asString()).isEqualTo(id.toString());
        assertThat(expired.get(0).get("aggregateVersion").asLong()).isEqualTo(2);
        assertThat(expired.get(0).get("correlationId").asString()).isEqualTo(correlation);
        assertThat(expired.get(0).get("payload").get("activityId").asString()).isEqualTo(activity.toString());
        assertThat(output.getAll()).contains("Inscrição expirada").contains(correlation);

        var res = call("GET", "/api/registrations/" + id, token("participant"), null);
        assertThat(res.json().get("status").asString()).isEqualTo("EXPIRED");
        assertThat(res.json().has("expiresAt")).isFalse();
        ContractValidators.assertValidResponse("GET", "/api/registrations/" + id, 200, "application/json", res.body());
    }

    @Test
    void aDeadlineStillAheadIsLeftAlone() {
        var activity = replicateActivity(1, "50.00");
        var id = registered(token("participant"), activity, "PENDING_PAYMENT");

        clock.set(now().plus(14, ChronoUnit.MINUTES));
        assertThat(job.expireDue()).isZero();

        assertThat(status(id)).isEqualTo("PENDING_PAYMENT");
        assertThat(outboxEnvelopes("registration.expired.v1")).isEmpty();
    }

    @Test
    void theFirstInLineIsPromotedInTheSameTransactionWhileTheWindowIsOpen() {
        var activity = replicateActivity(1, "50.00", true);
        var holder = registered(token("participant"), activity, "PENDING_PAYMENT");
        var first = registered(Participants.token(0), activity, "WAITLISTED");
        var second = registered(Participants.token(1), activity, "WAITLISTED");

        var later = now().plus(16, ChronoUnit.MINUTES);
        clock.set(later);
        job.expireDue();

        assertThat(status(holder)).isEqualTo("EXPIRED");
        assertThat(status(first)).isEqualTo("PENDING_PAYMENT");
        assertThat(status(second)).isEqualTo("WAITLISTED");
        assertThat(reserved(activity)).isEqualTo(1);
        var deadline = jdbc.sql("SELECT expires_at FROM registration WHERE id = ?").param(first)
                .query(java.sql.Timestamp.class).single().toInstant();
        assertThat(deadline).isEqualTo(later.plus(15, ChronoUnit.MINUTES));
        assertThat(outboxEnvelopes("registration.promoted.v1")).hasSize(1);
        assertThat(outboxEnvelopes("payment.requested.v1").stream()
                .filter(e -> e.get("aggregateId").asString().equals(first.toString()))).hasSize(1);
    }

    @Test
    void aPaidActivityWithTheWindowClosedLeavesTheSeatFree() {
        var opened = now();
        var closesAt = opened.plus(5, ChronoUnit.MINUTES);
        var activity = UUID.randomUUID();
        publishActivity("activity.published.v1", activity, 1, "50.00", opened.minus(1, ChronoUnit.HOURS), closesAt, 1,
                true);
        var holder = registered(token("participant"), activity, "PENDING_PAYMENT");
        var waiting = registered(Participants.token(0), activity, "WAITLISTED");

        clock.set(closesAt.plus(1, ChronoUnit.MINUTES));
        job.expireDue();

        assertThat(status(holder)).isEqualTo("EXPIRED");
        assertThat(status(waiting)).isEqualTo("WAITLISTED");
        assertThat(reserved(activity)).isZero();
        assertThat(outboxEnvelopes("registration.promoted.v1")).isEmpty();
    }

    @Test
    void aRegistrationThatLeftPendingPaymentIsNotExpired() {
        var activity = replicateActivity(2, "50.00");
        var cancelled = registered(token("participant"), activity, "PENDING_PAYMENT");
        assertThat(call("POST", "/api/registrations/" + cancelled + "/cancel", token("participant"), null).status())
                .isEqualTo(200);

        clock.set(now().plus(16, ChronoUnit.MINUTES));
        assertThat(job.expire(cancelled)).isFalse();

        assertThat(status(cancelled)).isEqualTo("CANCELLED");
        assertThat(reserved(activity)).isZero();
        assertThat(outboxEnvelopes("registration.expired.v1")).isEmpty();
    }

    @Test
    void oneFailingRegistrationDoesNotStopTheBatch(CapturedOutput output) {
        var activity = replicateActivity(2, "50.00");
        var failing = registered(token("participant"), activity, "PENDING_PAYMENT");
        var other = registered(Participants.token(0), activity, "PENDING_PAYMENT");
        jdbc.sql("""
                CREATE FUNCTION fail_one_expiry() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.id = '%s' AND NEW.status = 'EXPIRED' THEN RAISE EXCEPTION 'falha de teste'; END IF;
                    RETURN NEW;
                END $$
                """.formatted(failing)).update();
        jdbc.sql("CREATE TRIGGER fail_one_expiry BEFORE UPDATE ON registration FOR EACH ROW EXECUTE FUNCTION fail_one_expiry()")
                .update();

        clock.set(now().plus(16, ChronoUnit.MINUTES));
        assertThat(job.expireDue()).isEqualTo(1);

        assertThat(status(failing)).isEqualTo("PENDING_PAYMENT");
        assertThat(status(other)).isEqualTo("EXPIRED");
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(output.getAll()).contains("expiration_failed").contains(failing.toString());

        dropFailureTrigger();
        assertThat(job.expireDue()).as("a inscrição que falhou volta na próxima execução").isEqualTo(1);
        assertThat(status(failing)).isEqualTo("EXPIRED");
    }
}
