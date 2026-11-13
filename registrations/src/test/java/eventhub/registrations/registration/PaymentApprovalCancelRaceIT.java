package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** FR-008: aprovação e cancelamento simultâneos da mesma inscrição; exatamente um vence, sem estado contraditório. */
class PaymentApprovalCancelRaceIT extends IntegrationTestBase {

    @Test
    void exactlyOneOfApprovalAndCancellationWinsAndTheOccupancyStaysCoherent() throws Exception {
        var activity = replicateActivity(50, "50.00");
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 20; i++) {
                var token = Participants.token(i);
                var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}",
                        "Idempotency-Key", "k-" + UUID.randomUUID());
                var registration = UUID.fromString(res.json().get("id").asString());
                var payload = new LinkedHashMap<String, Object>();
                payload.put("registrationId", registration.toString());
                payload.put("paymentId", UUID.randomUUID().toString());
                payload.put("amount", "50.00");
                var start = new CountDownLatch(1);
                var cancel = pool.submit(() -> {
                    start.await();
                    return call("POST", "/api/registrations/" + registration + "/cancel", token, null).status();
                });
                var approve = pool.submit(() -> {
                    start.await();
                    return publishEvent("payments.events", "payment.approved.v1", payload.get("paymentId").toString(), 3,
                            payload, UUID.randomUUID());
                });
                start.countDown();
                assertThat(cancel.get()).isEqualTo(200);
                var messageId = approve.get();
                Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.sql(
                        "SELECT count(*) FROM processed_events WHERE message_id = ?").param(messageId)
                        .query(Long.class).single() == 1L);

                var confirmations = jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'registration.confirmed.v1'"
                        + " AND aggregate_id = ?").param(registration.toString()).query(Long.class).single();
                var cancelled = jdbc.sql("SELECT aggregate_version FROM outbox WHERE type = 'registration.cancelled.v1'"
                        + " AND aggregate_id = ?").param(registration.toString()).query(Long.class).single();
                assertThat(jdbc.sql("SELECT status FROM registration WHERE id = ?").param(registration)
                        .query(String.class).single()).isEqualTo("CANCELLED");
                if (confirmations == 1) {
                    assertThat(cancelled).as("aprovação venceu: CONFIRMED (2) e depois CANCELLED (3)").isEqualTo(3);
                } else {
                    assertThat(cancelled).as("cancelamento venceu: CANCELLED direto de PENDING_PAYMENT").isEqualTo(2);
                }
                assertThat(reserved(activity)).isZero();
            }
        }
    }
}
