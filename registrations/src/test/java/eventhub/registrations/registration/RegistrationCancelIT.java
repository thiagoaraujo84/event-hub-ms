package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import java.util.HashSet;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import eventhub.common.outbox.OutboxWriter;
import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** US1 (RF05, RN04): o dono cancela a inscrição confirmada e a vaga volta, na mesma transação do evento. */
class RegistrationCancelIT extends IntegrationTestBase {

    private static final UUID PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @MockitoSpyBean
    OutboxWriter outbox;

    private Response register(String token, UUID activityId) {
        return call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
    }

    private UUID registered(String token, UUID activityId) {
        var res = register(token, activityId);
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        return UUID.fromString(res.json().get("id").asString());
    }

    private Response cancel(String token, UUID registrationId, String... headers) {
        return call("POST", "/api/registrations/" + registrationId + "/cancel", token, null, headers);
    }

    private java.util.Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT status, version, waitlist_seq FROM registration WHERE id = ?").param(id).query()
                .singleRow();
    }

    private int capacity(UUID activityId) {
        return jdbc.sql("SELECT capacity FROM activity_capacity WHERE activity_id = ?").param(activityId)
                .query(Integer.class).single();
    }

    @Test
    void theOwnerCancelsAConfirmedRegistrationAndTheSeatIsReleased() {
        var activity = replicateActivity(2, "0.00");
        var id = registered(token("participant"), activity);
        registered(Participants.token(0), activity);
        var correlation = UUID.randomUUID().toString();

        var res = cancel(token("participant"), id, "X-Correlation-Id", correlation);

        assertThat(res.status()).as(res.body()).isEqualTo(200);
        ContractValidators.assertValidResponse("POST", "/api/registrations/" + id + "/cancel", 200,
                "application/json", res.body());
        assertThat(res.json().get("id").asString()).isEqualTo(id.toString());
        assertThat(res.json().get("status").asString()).isEqualTo("CANCELLED");
        var r = row(id);
        assertThat(r.get("status")).isEqualTo("CANCELLED");
        assertThat(r.get("version")).isEqualTo(3L);
        assertThat(r.get("waitlist_seq")).isNull();
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(capacity(activity)).isEqualTo(2);

        var cancelled = outboxEnvelopes("registration.cancelled.v1");
        assertThat(cancelled).hasSize(1);
        var event = cancelled.get(0);
        ContractValidators.assertValidEvent("registration.cancelled.v1", event);
        assertThat(event.get("aggregateId").asString()).isEqualTo(id.toString());
        assertThat(event.get("aggregateVersion").asLong()).isEqualTo(3L);
        assertThat(event.get("correlationId").asString()).isEqualTo(correlation);
        var payload = event.get("payload");
        var keys = new HashSet<String>();
        payload.propertyNames().forEach(keys::add);
        assertThat(keys).containsExactlyInAnyOrder("registrationId", "activityId", "participantId", "reason");
        assertThat(payload.get("reason").asString()).isEqualTo("PARTICIPANT_REQUEST");
        assertThat(payload.get("registrationId").asString()).isEqualTo(id.toString());
        assertThat(payload.get("activityId").asString()).isEqualTo(activity.toString());
        assertThat(payload.get("participantId").asString()).isEqualTo(PARTICIPANT.toString());
    }

    @Test
    void theOwnerCancelsAPendingPaymentAndTheSeatIsReleasedWithTheCancelledEvent() {
        var activity = replicateActivity(2, "50.00");
        var id = registered(token("participant"), activity);
        assertThat(row(id).get("status")).isEqualTo("PENDING_PAYMENT");

        var res = cancel(token("participant"), id);

        assertThat(res.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("POST", "/api/registrations/" + id + "/cancel", 200, "application/json",
                res.body());
        assertThat(res.json().get("status").asString()).isEqualTo("CANCELLED");
        assertThat(res.json().has("expiresAt")).isFalse();
        assertThat(reserved(activity)).isZero();
        var cancelled = outboxEnvelopes("registration.cancelled.v1");
        assertThat(cancelled).hasSize(1);
        ContractValidators.assertValidEvent("registration.cancelled.v1", cancelled.get(0));
        assertThat(cancelled.get(0).get("aggregateVersion").asLong()).isEqualTo(2);
        assertThat(cancel(token("participant"), id).status()).as("repetir não muda nada").isEqualTo(200);
        assertThat(outboxEnvelopes("registration.cancelled.v1")).hasSize(1);
    }

    @Test
    void cancellingAPendingPaymentPromotesAFreeQueueInTheSameTransaction() {
        var activity = replicateActivity(1, "50.00", true);
        var pending = registered(token("participant"), activity);
        var waiting = registered(Participants.token(0), activity);
        // a atividade passa a gratuita: a promoção segue o preço atual (S3)
        publishActivity("activity.updated.v1", activity, 1, "0.00", hoursAgo(1), inDays(1), 2, true);

        assertThat(cancel(token("participant"), pending).status()).isEqualTo(200);

        assertThat(row(waiting).get("status")).isEqualTo("CONFIRMED");
        assertThat(reserved(activity)).isEqualTo(1);
    }

    @Test
    void aPendingPaymentCannotBeCancelledAfterTheActivityStarts() {
        var activity = replicateActivity(2, "50.00");
        var id = registered(token("participant"), activity);
        startActivityNow(activity);

        var res = cancel(token("participant"), id);

        assertThat(res.status()).isEqualTo(422);
        assertThat(res.json().get("type").asString()).endsWith("/cancellation-closed");
        assertThat(row(id).get("status")).isEqualTo("PENDING_PAYMENT");
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(cancel(Participants.token(0), id).status()).as("só o dono").isEqualTo(404);
    }

    @Test
    void theReleasedSeatIsAvailableAndTakenByAnotherParticipant() {
        var activity = replicateActivity(1, "0.00");
        var id = registered(token("participant"), activity);
        assertThat(register(Participants.token(0), activity).status()).isEqualTo(409);

        assertThat(cancel(token("participant"), id).status()).isEqualTo(200);

        var availability = call("GET", "/api/activities/" + activity + "/availability", token("participant"), null);
        assertThat(availability.json().get("reserved").asInt()).isZero();
        assertThat(availability.json().get("capacity").asInt()).isEqualTo(1);
        assertThat(register(Participants.token(0), activity).json().get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(reserved(activity)).isEqualTo(1);
    }

    @Test
    void theSameParticipantCanRegisterAgainWithAnotherKey() {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);
        assertThat(cancel(token("participant"), id).status()).isEqualTo(200);

        var again = register(token("participant"), activity);

        assertThat(again.status()).isEqualTo(201);
        assertThat(again.json().get("id").asString()).isNotEqualTo(id.toString());
        assertThat(again.json().get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(reserved(activity)).isEqualTo(1);
    }

    @Test
    void aFailureWritingTheOutboxUndoesTheCancellationAndTheRetrySucceeds() {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);
        doThrow(new IllegalStateException("falha injetada na outbox")).doCallRealMethod().when(outbox)
                .write(eq("registration.cancelled.v1"), any(), anyLong(), any());

        var failed = cancel(token("participant"), id);

        assertThat(failed.status()).isEqualTo(500);
        assertThat(failed.json().get("type").asString()).endsWith("/internal-error");
        assertThat(failed.body()).doesNotContain("falha injetada").doesNotContain("Exception")
                .doesNotContain("outbox").doesNotContain("activity_capacity").doesNotContain("SELECT");
        assertThat(row(id).get("status")).isEqualTo("CONFIRMED");
        assertThat(row(id).get("version")).isEqualTo(2L);
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(outboxEnvelopes("registration.cancelled.v1")).isEmpty();

        var retry = cancel(token("participant"), id);

        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.json().get("status").asString()).isEqualTo("CANCELLED");
        assertThat(reserved(activity)).isZero();
        assertThat(outboxEnvelopes("registration.cancelled.v1")).hasSize(1);
    }

    @Test
    void theCancelledRegistrationIsStillReadableByTheOwnerOnly() {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);
        cancel(token("participant"), id);

        var get = call("GET", "/api/registrations/" + id, token("participant"), null);
        assertThat(get.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("GET", "/api/registrations/" + id, 200, "application/json", get.body());
        assertThat(get.json().get("status").asString()).isEqualTo("CANCELLED");
        var list = call("GET", "/api/registrations", token("participant"), null).json();
        assertThat(list.get(0).get("id").asString()).isEqualTo(id.toString());
        assertThat(list.get(0).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(call("GET", "/api/registrations/" + id, Participants.token(0), null).status()).isEqualTo(404);
    }

    @Test
    void anExpiredOrRejectedRegistrationCannotBeCancelled() {
        var activity = replicateActivity(5, "50.00");
        for (var terminal : new String[] {"EXPIRED", "PAYMENT_REJECTED"}) {
            var id = registered(token("participant"), activity);
            jdbc.sql("UPDATE registration SET status = ?, version = 2 WHERE id = ?").params(terminal, id).update();
            jdbc.sql("UPDATE activity_capacity SET reserved = reserved - 1 WHERE activity_id = ?").param(activity).update();
            var outboxBefore = jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();

            var res = cancel(token("participant"), id);

            assertThat(res.status()).as(terminal).isEqualTo(409);
            assertThat(res.json().get("type").asString()).endsWith("/registration-not-cancellable");
            ContractValidators.assertValidResponse("POST", "/api/registrations/" + id + "/cancel", 409,
                    "application/problem+json", res.body());
            assertThat(row(id).get("status")).isEqualTo(terminal);
            assertThat(row(id).get("version")).isEqualTo(2L);
            assertThat(reserved(activity)).isZero();
            assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isEqualTo(outboxBefore);
        }
    }
}
