package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** US2, T06 lado Inscrições (FR-005, FR-006): `payment.rejected.v1` leva PENDING_PAYMENT a PAYMENT_REJECTED e libera a vaga. */
@ExtendWith(OutputCaptureExtension.class)
class PaymentRejectionIT extends IntegrationTestBase {

    private static final String DLQ = "registrations.core.dlq";

    @AfterEach
    void drainDlq() {
        while (rabbit.receive(DLQ) != null) {
            // não vaza para o próximo teste
        }
    }

    private UUID registered(String token, UUID activity, String expected) {
        var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        assertThat(res.json().get("status").asString()).isEqualTo(expected);
        return UUID.fromString(res.json().get("id").asString());
    }

    private static Map<String, Object> rejection(UUID registrationId, UUID paymentId, String reason) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", registrationId.toString());
        payload.put("paymentId", paymentId.toString());
        payload.put("reason", reason);
        return payload;
    }

    private UUID reject(UUID registrationId, String reason) {
        var paymentId = UUID.randomUUID();
        return publishEvent("payments.events", "payment.rejected.v1", paymentId.toString(), 3,
                rejection(registrationId, paymentId, reason), UUID.randomUUID());
    }

    private void awaitConsumed(UUID messageId) {
        Awaitility.await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> jdbc.sql("SELECT count(*) FROM processed_events WHERE message_id = ?").param(messageId)
                        .query(Long.class).single() == 1L);
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM registration WHERE id = ?").param(id).query(String.class).single();
    }

    private long version(UUID id) {
        return jdbc.sql("SELECT version FROM registration WHERE id = ?").param(id).query(Long.class).single();
    }

    @Test
    void everyReasonRejectsThePendingRegistrationAndFreesTheSeat() {
        var activity = replicateActivity(5, "50.00");
        var outboxBefore = 0L;
        for (var reason : new String[] {"REFUSED", "EXPIRED", "PROVIDER_UNAVAILABLE", "PROFILE_INCOMPLETE"}) {
            var id = registered(token("participant"), activity, "PENDING_PAYMENT");
            outboxBefore = jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();

            awaitConsumed(reject(id, reason));

            assertThat(status(id)).as(reason).isEqualTo("PAYMENT_REJECTED");
            assertThat(version(id)).isEqualTo(2);
            assertThat(reserved(activity)).isZero();
            assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single())
                    .as("PAYMENT_REJECTED não tem evento de inscrição").isEqualTo(outboxBefore);
            var res = call("GET", "/api/registrations/" + id, token("participant"), null);
            assertThat(res.json().has("expiresAt")).isFalse();
            ContractValidators.assertValidResponse("GET", "/api/registrations/" + id, 200, "application/json",
                    res.body());
        }
    }

    @Test
    void aRejectionAfterTheDeadlineStillRejects() {
        var activity = replicateActivity(1, "50.00");
        var id = registered(token("participant"), activity, "PENDING_PAYMENT");
        clock.set(Instant.now().plus(16, ChronoUnit.MINUTES));

        awaitConsumed(reject(id, "REFUSED"));

        assertThat(status(id)).isEqualTo("PAYMENT_REJECTED");
        assertThat(reserved(activity)).isZero();
    }

    @Test
    void theFirstInLineIsPromotedUnlessThePaidWindowIsClosed() {
        var open = replicateActivity(1, "50.00", true);
        var holder = registered(token("participant"), open, "PENDING_PAYMENT");
        var waiting = registered(Participants.token(0), open, "WAITLISTED");

        awaitConsumed(reject(holder, "REFUSED"));

        assertThat(status(waiting)).isEqualTo("PENDING_PAYMENT");
        assertThat(reserved(open)).isEqualTo(1);

        var now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        var closesAt = now.plus(5, ChronoUnit.MINUTES);
        var closing = UUID.randomUUID();
        publishActivity("activity.published.v1", closing, 1, "50.00", now.minus(1, ChronoUnit.HOURS), closesAt, 1, true);
        var closingHolder = registered(token("participant"), closing, "PENDING_PAYMENT");
        var closingWaiting = registered(Participants.token(1), closing, "WAITLISTED");
        clock.set(closesAt.plus(1, ChronoUnit.MINUTES));

        awaitConsumed(reject(closingHolder, "EXPIRED"));

        assertThat(status(closingWaiting)).isEqualTo("WAITLISTED");
        assertThat(reserved(closing)).isZero();
    }

    @Test
    void anyOtherStateIsLeftAloneWithALog(CapturedOutput output) {
        var activity = replicateActivity(5, "50.00");
        var id = registered(token("participant"), activity, "PENDING_PAYMENT");
        for (var other : new String[] {"CONFIRMED", "EXPIRED", "CANCELLED", "PAYMENT_REJECTED"}) {
            jdbc.sql("UPDATE registration SET status = ?, version = 7 WHERE id = ?").params(other, id).update();
            var reservedBefore = reserved(activity);

            awaitConsumed(reject(id, "REFUSED"));

            assertThat(status(id)).as(other).isEqualTo(other);
            assertThat(version(id)).isEqualTo(7);
            assertThat(reserved(activity)).isEqualTo(reservedBefore);
        }
        assertThat(output.getAll()).contains("payment_rejected_ignored").contains(id.toString());
    }

    @Test
    void aRepeatedMessageHasNoNewEffect() {
        var activity = replicateActivity(2, "50.00");
        var id = registered(token("participant"), activity, "PENDING_PAYMENT");
        registered(Participants.token(0), activity, "PENDING_PAYMENT");
        var paymentId = UUID.randomUUID();
        var messageId = UUID.randomUUID();
        var payload = rejection(id, paymentId, "REFUSED");

        awaitConsumed(publishEvent(messageId, "payments.events", "payment.rejected.v1", paymentId.toString(), 3, payload,
                UUID.randomUUID()));
        publishEvent(messageId, "payments.events", "payment.rejected.v1", paymentId.toString(), 3, payload,
                UUID.randomUUID());

        Awaitility.await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3))
                .until(() -> reserved(activity) == 1);
        assertThat(version(id)).isEqualTo(2);
    }

    @Test
    void anUnknownRegistrationGoesThroughRetryToTheDlq() {
        reject(UUID.randomUUID(), "REFUSED");

        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> rabbit.receive(DLQ) != null);
    }

    @Test
    void rejectionAndCancellationOfTheSameRegistrationLeaveOneOutcome() throws Exception {
        var activity = replicateActivity(50, "50.00");
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 10; i++) {
                var token = Participants.token(i);
                var id = registered(token, activity, "PENDING_PAYMENT");
                var start = new CountDownLatch(1);
                var cancel = pool.submit(() -> {
                    start.await();
                    return call("POST", "/api/registrations/" + id + "/cancel", token, null).status();
                });
                var rejected = pool.submit(() -> {
                    start.await();
                    return reject(id, "REFUSED");
                });
                start.countDown();
                var cancelStatus = cancel.get();
                awaitConsumed(rejected.get());

                var status = status(id);
                if (cancelStatus == 200) {
                    assertThat(status).isEqualTo("CANCELLED");
                } else {
                    assertThat(cancelStatus).isEqualTo(409);
                    assertThat(status).isEqualTo("PAYMENT_REJECTED");
                }
                assertThat(reserved(activity)).as("a vaga é liberada uma vez").isZero();
            }
        }
    }
}
