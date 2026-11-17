package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** US6 (RF06, FR-010 a FR-013): a promoção segue o preço atual; paga vai a PENDING_PAYMENT e pede a cobrança. */
class PaidWaitlistPromotionIT extends IntegrationTestBase {

    private UUID registered(String token, UUID activity, String expected) {
        var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        assertThat(res.json().get("status").asString()).isEqualTo(expected);
        return UUID.fromString(res.json().get("id").asString());
    }

    private void cancel(String token, UUID id, String... headers) {
        assertThat(call("POST", "/api/registrations/" + id + "/cancel", token, null, headers).status()).isEqualTo(200);
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM registration WHERE id = ?").param(id).query(String.class).single();
    }

    private UUID paidActivity(Instant closesAt) {
        var id = UUID.randomUUID();
        publishActivity("activity.published.v1", id, 1, "50.00", hoursAgo(1), closesAt, 1, true);
        return id;
    }

    @Test
    void aCancellationPromotesTheFirstInLineToPendingPaymentWithANewDeadlineAndChargeRequest() {
        var activity = paidActivity(inDays(1));
        var holder = registered(token("participant"), activity, "PENDING_PAYMENT");
        var first = registered(Participants.token(0), activity, "WAITLISTED");
        var second = registered(Participants.token(1), activity, "WAITLISTED");
        var now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        clock.set(now);
        var correlation = UUID.randomUUID().toString();

        cancel(token("participant"), holder, "X-Correlation-Id", correlation);

        assertThat(status(first)).isEqualTo("PENDING_PAYMENT");
        assertThat(status(second)).isEqualTo("WAITLISTED");
        assertThat(reserved(activity)).isEqualTo(1);
        var expiresAt = jdbc.sql("SELECT expires_at FROM registration WHERE id = ?").param(first)
                .query(java.sql.Timestamp.class).single().toInstant();
        assertThat(expiresAt).isEqualTo(now.plus(15, ChronoUnit.MINUTES));
        var promoted = outboxEnvelopes("registration.promoted.v1");
        assertThat(promoted).hasSize(1);
        ContractValidators.assertValidEvent("registration.promoted.v1", promoted.get(0));
        assertThat(promoted.get(0).get("payload").get("status").asString()).isEqualTo("PENDING_PAYMENT");
        assertThat(promoted.get(0).get("aggregateVersion").asLong()).isEqualTo(2);
        var requests = outboxEnvelopes("payment.requested.v1").stream()
                .filter(e -> e.get("aggregateId").asString().equals(first.toString())).toList();
        assertThat(requests).hasSize(1);
        ContractValidators.assertValidEvent("payment.requested.v1", requests.get(0));
        assertThat(requests.get(0).get("aggregateVersion").asLong()).isEqualTo(2);
        assertThat(requests.get(0).get("payload").get("amount").asString()).isEqualTo("50.00");
        assertThat(requests.get(0).get("correlationId").asString()).isEqualTo(correlation);
        assertThat(promoted.get(0).get("correlationId").asString()).isEqualTo(correlation);
        assertThat(outboxEnvelopes("registration.confirmed.v1")).isEmpty();
        assertThat(jdbc.sql("SELECT correlation_id FROM registration WHERE id = ?").param(first).query(UUID.class)
                .single()).as("a promovida guarda o correlationId da causa (R2 da S5)").hasToString(correlation);
    }

    @Test
    void thePromotionFollowsTheCurrentPrice() {
        var becomesFree = paidActivity(inDays(1));
        var holder = registered(token("participant"), becomesFree, "PENDING_PAYMENT");
        var waiting = registered(Participants.token(0), becomesFree, "WAITLISTED");
        publishActivity("activity.updated.v1", becomesFree, 1, "0.00", hoursAgo(1), inDays(1), 2, true);
        cancel(token("participant"), holder);
        assertThat(status(waiting)).isEqualTo("CONFIRMED");

        var becomesPaid = UUID.randomUUID();
        publishActivity("activity.published.v1", becomesPaid, 1, "0.00", hoursAgo(1), inDays(1), 1, true);
        var confirmed = registered(Participants.token(1), becomesPaid, "CONFIRMED");
        var queued = registered(Participants.token(2), becomesPaid, "WAITLISTED");
        publishActivity("activity.updated.v1", becomesPaid, 1, "30.00", hoursAgo(1), inDays(1), 2, true);
        cancel(Participants.token(1), confirmed);

        assertThat(status(queued)).isEqualTo("PENDING_PAYMENT");
        var request = outboxEnvelopes("payment.requested.v1").stream()
                .filter(e -> e.get("aggregateId").asString().equals(queued.toString())).toList();
        assertThat(request.get(0).get("payload").get("amount").asString()).isEqualTo("30.00");
    }

    @Test
    void afterTheWindowClosesAPaidActivityPromotesNoOneButAFreeOneStillDoes() {
        var closesAt = inDays(1);
        var paid = paidActivity(closesAt);
        var paidHolder = registered(token("participant"), paid, "PENDING_PAYMENT");
        var paidWaiting = registered(Participants.token(0), paid, "WAITLISTED");
        var free = UUID.randomUUID();
        publishActivity("activity.published.v1", free, 1, "0.00", hoursAgo(1), closesAt, 1, true);
        var freeHolder = registered(token("participant"), free, "CONFIRMED");
        var freeWaiting = registered(Participants.token(0), free, "WAITLISTED");
        clock.set(closesAt.plus(1, ChronoUnit.MINUTES));
        var promotedBefore = outboxEnvelopes("registration.promoted.v1").size();

        cancel(token("participant"), paidHolder);
        assertThat(status(paidWaiting)).isEqualTo("WAITLISTED");
        assertThat(reserved(paid)).as("a vaga fica livre, exceção da FR-013").isZero();
        assertThat(outboxEnvelopes("registration.promoted.v1")).hasSize(promotedBefore);

        cancel(token("participant"), freeHolder);
        assertThat(status(freeWaiting)).isEqualTo("CONFIRMED");
    }
}
