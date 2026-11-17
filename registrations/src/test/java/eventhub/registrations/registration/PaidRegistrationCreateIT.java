package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** US1 (RF07, RN02, FR-001 a FR-005): a inscrição paga reserva a vaga até o pagamento e pede a cobrança. */
class PaidRegistrationCreateIT extends IntegrationTestBase {

    private static final UUID PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private Response register(String token, UUID activityId, String... extra) {
        var headers = new String[extra.length + 2];
        headers[0] = "Idempotency-Key";
        headers[1] = "k-" + UUID.randomUUID();
        System.arraycopy(extra, 0, headers, 2, extra.length);
        return call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}", headers);
    }

    /** Atividade paga aberta desde 1 h antes de {@code now}, que fecha em {@code closesAt}. */
    private UUID paidActivity(int capacity, Instant now, Instant closesAt, boolean waitlist) {
        var id = UUID.randomUUID();
        publishActivity("activity.published.v1", id, capacity, "50.00", now.minus(1, ChronoUnit.HOURS), closesAt, 1,
                waitlist);
        return id;
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    @Test
    void aPaidActivityWithRoomReservesTheSeatAsPendingPaymentAndRequestsTheCharge() {
        var now = now();
        clock.set(now);
        var activity = paidActivity(10, now, now.plus(1, ChronoUnit.HOURS), false);
        var correlation = UUID.randomUUID().toString();

        var res = register(token("participant"), activity, "X-Correlation-Id", correlation);

        assertThat(res.status()).as(res.body()).isEqualTo(201);
        ContractValidators.assertValidResponse("POST", "/api/registrations", 201, "application/json", res.body());
        assertThat(res.json().get("status").asString()).isEqualTo("PENDING_PAYMENT");
        assertThat(Instant.parse(res.json().get("expiresAt").asString())).isEqualTo(now.plus(15, ChronoUnit.MINUTES));
        assertThat(reserved(activity)).isEqualTo(1);
        var id = res.json().get("id").asString();

        var created = outboxEnvelopes("registration.created.v1");
        var requested = outboxEnvelopes("payment.requested.v1");
        assertThat(created).hasSize(1);
        assertThat(requested).hasSize(1);
        assertThat(outboxEnvelopes("registration.confirmed.v1")).isEmpty();
        ContractValidators.assertValidEvent("registration.created.v1", created.get(0));
        ContractValidators.assertValidEvent("payment.requested.v1", requested.get(0));
        assertThat(created.get(0).get("aggregateVersion").asLong()).isEqualTo(1);
        assertThat(created.get(0).get("payload").get("status").asString()).isEqualTo("PENDING_PAYMENT");
        var request = requested.get(0);
        assertThat(request.get("aggregateId").asString()).isEqualTo(id);
        assertThat(request.get("aggregateVersion").asLong()).isEqualTo(1);
        assertThat(request.get("payload").get("registrationId").asString()).isEqualTo(id);
        assertThat(request.get("payload").get("participantId").asString()).isEqualTo(PARTICIPANT.toString());
        assertThat(request.get("payload").get("amount").asString()).isEqualTo("50.00");
        assertThat(Instant.parse(request.get("payload").get("expiresAt").asString()))
                .isEqualTo(now.plus(15, ChronoUnit.MINUTES));
        assertThat(created.get(0).get("correlationId").asString()).isEqualTo(correlation);
        assertThat(request.get("correlationId").asString()).isEqualTo(correlation);
    }

    /** T22, RN08: o prazo da reserva nunca passa do encerramento da janela. */
    @Test
    void aWindowClosingBeforeTheTtlCapsTheDeadline() {
        var now = now();
        clock.set(now);
        var closesAt = now.plus(5, ChronoUnit.MINUTES);
        var activity = paidActivity(10, now, closesAt, false);

        var res = register(token("participant"), activity);

        assertThat(Instant.parse(res.json().get("expiresAt").asString())).isEqualTo(closesAt);
        assertThat(Instant.parse(outboxEnvelopes("payment.requested.v1").get(0).get("payload").get("expiresAt")
                .asString())).isEqualTo(closesAt);
    }

    @Test
    void aFullPaidActivityFollowsTheFreeRules() {
        var now = now();
        var noQueue = paidActivity(1, now, now.plus(1, ChronoUnit.DAYS), false);
        var withQueue = paidActivity(1, now, now.plus(1, ChronoUnit.DAYS), true);
        register(Participants.token(0), noQueue);
        register(Participants.token(0), withQueue);
        var requestsBefore = outboxEnvelopes("payment.requested.v1").size();

        var full = register(Participants.token(1), noQueue);
        var waitlisted = register(Participants.token(1), withQueue);

        assertThat(full.status()).isEqualTo(409);
        assertThat(full.json().get("type").asString()).endsWith("/activity-full");
        assertThat(waitlisted.status()).isEqualTo(201);
        assertThat(waitlisted.json().get("status").asString()).isEqualTo("WAITLISTED");
        assertThat(waitlisted.json().has("expiresAt")).isFalse();
        assertThat(reserved(noQueue)).isEqualTo(1);
        assertThat(reserved(withQueue)).isEqualTo(1);
        assertThat(outboxEnvelopes("payment.requested.v1")).hasSize(requestsBefore);
    }

    @Test
    void aPendingPaymentIsAnActiveRegistration() {
        var now = now();
        var activity = paidActivity(10, now, now.plus(1, ChronoUnit.DAYS), false);
        assertThat(register(token("participant"), activity).status()).isEqualTo(201);

        var again = register(token("participant"), activity);

        assertThat(again.status()).isEqualTo(409);
        assertThat(again.json().get("type").asString()).endsWith("/already-registered");
        assertThat(reserved(activity)).isEqualTo(1);
    }

    /** T22, RN08: a partir do encerramento da janela, a inscrição paga é recusada sem reservar nem pedir cobrança. */
    @Test
    void aPaidRegistrationAtOrAfterTheWindowCloseIs422() {
        var now = now();
        var closesAt = now.plus(5, ChronoUnit.MINUTES);
        var activity = paidActivity(10, now, closesAt, false);

        for (var at : new Instant[] {closesAt, closesAt.plusSeconds(1)}) {
            clock.set(at);
            var res = register(token("participant"), activity);

            assertThat(res.status()).isEqualTo(422);
            assertThat(res.json().get("type").asString()).endsWith("/registration-closed");
        }
        assertThat(reserved(activity)).isZero();
        assertThat(outboxEnvelopes("payment.requested.v1")).isEmpty();
    }
}
