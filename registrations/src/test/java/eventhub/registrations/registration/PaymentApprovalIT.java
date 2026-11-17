package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;

/** US3, T04 (lado Inscrições), FR-006 a FR-008: só `payment.approved.v1` dentro do prazo confirma, uma vez. */
@ExtendWith(OutputCaptureExtension.class)
class PaymentApprovalIT extends IntegrationTestBase {

    private static final String DLQ = "registrations.core.dlq";

    @AfterEach
    void drainDlq() {
        while (rabbit.receive(DLQ) != null) {
            // não vaza para o próximo teste
        }
    }

    private UUID pendingPayment(UUID activity) {
        var res = call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.json().get("status").asString()).isEqualTo("PENDING_PAYMENT");
        return UUID.fromString(res.json().get("id").asString());
    }

    private static Map<String, Object> approval(UUID registrationId, UUID paymentId) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", registrationId.toString());
        payload.put("paymentId", paymentId.toString());
        payload.put("amount", "50.00");
        return payload;
    }

    private UUID approve(UUID registrationId, UUID paymentId, UUID correlation) {
        return publishEvent("payments.events", "payment.approved.v1", paymentId.toString(), 3,
                approval(registrationId, paymentId), correlation);
    }

    private void awaitConsumed(UUID messageId) {
        Awaitility.await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> jdbc.sql("SELECT count(*) FROM processed_events WHERE message_id = ?").param(messageId)
                        .query(Long.class).single() == 1L);
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM registration WHERE id = ?").param(id).query(String.class).single();
    }

    @Test
    void anApprovalWithinTheDeadlineConfirmsWithoutTouchingTheOccupancy() {
        var activity = replicateActivity(5, "50.00");
        var registration = pendingPayment(activity);
        var correlation = UUID.randomUUID();

        awaitConsumed(approve(registration, UUID.randomUUID(), correlation));

        assertThat(status(registration)).isEqualTo("CONFIRMED");
        assertThat(reserved(activity)).isEqualTo(1);
        var confirmed = outboxEnvelopes("registration.confirmed.v1");
        assertThat(confirmed).hasSize(1);
        ContractValidators.assertValidEvent("registration.confirmed.v1", confirmed.get(0));
        assertThat(confirmed.get(0).get("aggregateId").asString()).isEqualTo(registration.toString());
        assertThat(confirmed.get(0).get("aggregateVersion").asLong()).isEqualTo(2);
        assertThat(confirmed.get(0).get("correlationId").asString()).isEqualTo(correlation.toString());
        var query = call("GET", "/api/registrations/" + registration, token("participant"), null).json();
        assertThat(query.get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(query.has("expiresAt")).isFalse();
    }

    @Test
    void theSameMessageTwiceConfirmsOnce() {
        var activity = replicateActivity(5, "50.00");
        var registration = pendingPayment(activity);
        var payment = UUID.randomUUID();
        var messageId = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        for (int i = 0; i < 2; i++) {
            publishEvent(messageId, "payments.events", "payment.approved.v1", payment.toString(), 3,
                    approval(registration, payment), correlation);
        }
        awaitConsumed(messageId);
        Awaitility.await().pollDelay(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5))
                .until(() -> rabbit.receive("registrations.core.dlq") == null);

        assertThat(outboxEnvelopes("registration.confirmed.v1")).hasSize(1);
        assertThat(status(registration)).isEqualTo("CONFIRMED");
    }

    @Test
    void aLateApprovalOrOneForAConfirmedOrCancelledRegistrationChangesNothing(CapturedOutput output) {
        var activity = replicateActivity(5, "50.00");
        var late = pendingPayment(activity);
        var expiresAt = Instant.parse(call("GET", "/api/registrations/" + late, token("participant"), null).json()
                .get("expiresAt").asString());
        clock.set(expiresAt);
        var latePayment = UUID.randomUUID();
        awaitConsumed(approve(late, latePayment, UUID.randomUUID()));
        clock.reset();
        assertThat(status(late)).isEqualTo("PENDING_PAYMENT");
        assertThat(output.getAll()).contains("late_payment_ignored").contains(late.toString())
                .contains(latePayment.toString());

        jdbc.sql("UPDATE registration SET status = 'CANCELLED' WHERE id = ?").param(late).update();
        awaitConsumed(approve(late, UUID.randomUUID(), UUID.randomUUID()));
        assertThat(status(late)).isEqualTo("CANCELLED");

        var other = replicateActivity(5, "50.00");
        var confirmed = pendingPayment(other);
        awaitConsumed(approve(confirmed, UUID.randomUUID(), UUID.randomUUID()));
        var events = jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();
        awaitConsumed(approve(confirmed, UUID.randomUUID(), UUID.randomUUID()));

        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isEqualTo(events);
        assertThat(outboxEnvelopes("registration.confirmed.v1")).hasSize(1);
        assertThat(reserved(activity)).isEqualTo(1);
    }

    @Test
    void anApprovalForAnUnknownRegistrationIsAConsumptionFailure() {
        approve(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> rabbit.receive(DLQ) != null);
        assertThat(outboxEnvelopes("registration.confirmed.v1")).isEmpty();
    }

    @Test
    void anApprovalForAnExpiredOrRejectedRegistrationIsIgnored(CapturedOutput output) {
        var activity = replicateActivity(5, "50.00");
        for (var terminal : new String[] {"EXPIRED", "PAYMENT_REJECTED"}) {
            var registration = pendingPayment(activity);
            jdbc.sql("UPDATE registration SET status = ?, version = 2 WHERE id = ?").params(terminal, registration)
                    .update();

            awaitConsumed(approve(registration, UUID.randomUUID(), UUID.randomUUID()));

            assertThat(status(registration)).as(terminal).isEqualTo(terminal);
            assertThat(outboxEnvelopes("registration.confirmed.v1")).isEmpty();
            assertThat(output.getAll()).contains("late_payment_ignored").contains(registration.toString());
        }
    }
}
