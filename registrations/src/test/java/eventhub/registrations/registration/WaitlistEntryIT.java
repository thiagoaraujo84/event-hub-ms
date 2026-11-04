package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import java.util.HashSet;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import eventhub.registrations.outbox.OutboxWriter;
import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** US3 (FR-010 a FR-014): sem vaga e com lista de espera, a inscrição nasce WAITLISTED, sem ocupar vaga, em ordem. */
class WaitlistEntryIT extends IntegrationTestBase {

    @MockitoSpyBean
    OutboxWriter outbox;

    private Response register(String token, UUID activityId, String key) {
        return call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", key);
    }

    private Response register(String token, UUID activityId) {
        return register(token, activityId, "k-" + UUID.randomUUID());
    }

    /** Atividade com lista de espera e uma vaga, já ocupada pelo participante de seed. */
    private UUID fullActivityWithWaitlist() {
        var activity = replicateActivity(1, "0.00", true);
        assertThat(register(token("participant"), activity).status()).isEqualTo(201);
        return activity;
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private Long waitlistSeq(UUID id) {
        return jdbc.sql("SELECT waitlist_seq FROM registration WHERE id = ?").param(id).query(Long.class).single();
    }

    @Test
    void aFullActivityWithWaitlistCreatesAWaitlistedRegistrationWithoutTakingASeat() {
        var activity = fullActivityWithWaitlist();

        var res = register(Participants.token(0), activity);

        assertThat(res.status()).as(res.body()).isEqualTo(201);
        ContractValidators.assertValidResponse("POST", "/api/registrations", 201, "application/json", res.body());
        assertThat(res.json().get("status").asString()).isEqualTo("WAITLISTED");
        var id = UUID.fromString(res.json().get("id").asString());
        var row = jdbc.sql("SELECT status, version, waitlist_seq FROM registration WHERE id = ?").param(id).query()
                .singleRow();
        assertThat(row.get("status")).isEqualTo("WAITLISTED");
        assertThat(row.get("version")).isEqualTo(1L);
        assertThat(row.get("waitlist_seq")).isNotNull();
        assertThat(reserved(activity)).isEqualTo(1);

        var created = outboxEnvelopes("registration.created.v1").stream()
                .filter(e -> e.get("aggregateId").asString().equals(id.toString())).toList();
        assertThat(created).hasSize(1);
        ContractValidators.assertValidEvent("registration.created.v1", created.get(0));
        assertThat(created.get(0).get("aggregateVersion").asLong()).isEqualTo(1L);
        assertThat(created.get(0).get("payload").get("status").asString()).isEqualTo("WAITLISTED");
        assertThat(outboxEnvelopes("registration.confirmed.v1"))
                .noneMatch(e -> e.get("aggregateId").asString().equals(id.toString()));
    }

    @Test
    void entriesKeepTheirArrivalOrder() {
        var activity = fullActivityWithWaitlist();

        var first = UUID.fromString(register(Participants.token(0), activity).json().get("id").asString());
        var second = UUID.fromString(register(Participants.token(1), activity).json().get("id").asString());

        assertThat(waitlistSeq(second)).isGreaterThan(waitlistSeq(first));
        assertThat(queue(activity)).containsExactly(first, second);
    }

    @Test
    void withoutWaitlistAFullActivityIsStill409AndLeavesNothing() {
        var activity = replicateActivity(1, "0.00", false);
        assertThat(register(token("participant"), activity).status()).isEqualTo(201);

        var res = register(Participants.token(0), activity);

        assertThat(res.status()).isEqualTo(409);
        assertThat(res.json().get("type").asString()).endsWith("/activity-full");
        assertThat(count("SELECT count(*) FROM registration")).isEqualTo(1L);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(2L);
    }

    @Test
    void someoneAlreadyInTheQueueOrConfirmedGets409AlreadyRegistered() {
        var activity = fullActivityWithWaitlist();
        assertThat(register(Participants.token(0), activity).status()).isEqualTo(201);

        for (var token : new String[] {Participants.token(0), token("participant")}) {
            var res = register(token, activity);
            assertThat(res.status()).isEqualTo(409);
            assertThat(res.json().get("type").asString()).endsWith("/already-registered");
        }
        assertThat(queue(activity)).hasSize(1);
    }

    @Test
    void repeatingTheRequestWithTheSameKeyReturnsTheSameWaitlistedRegistration() {
        var activity = fullActivityWithWaitlist();
        var first = register(Participants.token(0), activity, "same-key");
        var events = count("SELECT count(*) FROM outbox");

        var again = register(Participants.token(0), activity, "same-key");

        assertThat(again.status()).isEqualTo(201);
        assertThat(again.json().get("id").asString()).isEqualTo(first.json().get("id").asString());
        assertThat(again.json().get("status").asString()).isEqualTo("WAITLISTED");
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(events);
        assertThat(queue(activity)).hasSize(1);
    }

    @Test
    void paidActivityAndClosedWindowAre422BeforeAnyQueueDecision() {
        var paid = replicateActivity(1, "10.00", true);
        assertThat(register(Participants.token(0), paid).json().get("type").asString())
                .endsWith("/paid-activity-not-supported");
        var closed = UUID.randomUUID();
        publishActivity("activity.published.v1", closed, 1, "0.00", hoursAgo(5), java.time.Instant.now().minusSeconds(1),
                1, true);
        assertThat(register(Participants.token(0), closed).json().get("type").asString())
                .endsWith("/registration-closed");
        assertThat(count("SELECT count(*) FROM registration")).isZero();
    }

    @Test
    void theOwnerSeesTheWaitlistedRegistrationAndOthersGet404() {
        var activity = fullActivityWithWaitlist();
        var id = register(Participants.token(0), activity).json().get("id").asString();

        var get = call("GET", "/api/registrations/" + id, Participants.token(0), null);
        assertThat(get.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("GET", "/api/registrations/" + id, 200, "application/json", get.body());
        assertThat(get.json().get("status").asString()).isEqualTo("WAITLISTED");
        assertThat(call("GET", "/api/registrations", Participants.token(0), null).json().get(0).get("status").asString())
                .isEqualTo("WAITLISTED");
        assertThat(call("GET", "/api/registrations/" + id, Participants.token(1), null).status()).isEqualTo(404);
    }

    @Test
    void aFailureWhileEnteringTheQueueLeavesNothingAndTheRetrySucceeds() {
        var activity = fullActivityWithWaitlist();
        doThrow(new IllegalStateException("falha injetada")).doCallRealMethod().when(outbox)
                .write(eq("registration.created.v1"), any(), anyLong(), argThat(p -> "WAITLISTED".equals(p.get("status"))));

        var failed = register(Participants.token(0), activity, "k-retry");

        assertThat(failed.status()).isEqualTo(500);
        assertThat(failed.json().get("type").asString()).endsWith("/internal-error");
        assertThat(failed.body()).doesNotContain("falha injetada").doesNotContain("Exception");
        assertThat(count("SELECT count(*) FROM registration")).isEqualTo(1L);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(2L);
        assertThat(reserved(activity)).isEqualTo(1);

        var retry = register(Participants.token(0), activity, "k-retry");

        assertThat(retry.status()).isEqualTo(201);
        assertThat(retry.json().get("status").asString()).isEqualTo("WAITLISTED");
        assertThat(queue(activity)).hasSize(1);
    }

    @Test
    void availabilityShowsOnlyTheContractFieldsAndDoesNotCountTheQueue() {
        var activity = fullActivityWithWaitlist();
        register(Participants.token(0), activity);

        var res = call("GET", "/api/activities/" + activity + "/availability", Participants.token(0), null);

        assertThat(res.status()).isEqualTo(200);
        var keys = new HashSet<String>();
        res.json().propertyNames().forEach(keys::add);
        assertThat(keys).containsExactlyInAnyOrder("activityId", "capacity", "reserved", "registrationOpensAt",
                "registrationClosesAt");
        assertThat(res.json().get("reserved").asInt()).isEqualTo(1);
    }
}
