package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.support.TransactionTemplate;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;
import eventhub.registrations.waitlist.WaitlistPromotion;
import tools.jackson.databind.JsonNode;

/** US4 (T18, SC-001, SC-002): a vaga liberada vai ao primeiro da fila na mesma transação do cancelamento. */
@ExtendWith(OutputCaptureExtension.class)
class WaitlistPromotionIT extends IntegrationTestBase {

    @Autowired
    WaitlistPromotion promotion;
    @Autowired
    TransactionTemplate tx;

    private Response register(String token, UUID activityId, String key) {
        return call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", key);
    }

    private UUID registered(String token, UUID activityId, String expectedStatus) {
        var res = register(token, activityId, "k-" + UUID.randomUUID());
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        assertThat(res.json().get("status").asString()).isEqualTo(expectedStatus);
        return UUID.fromString(res.json().get("id").asString());
    }

    private Response cancel(String token, UUID id, String... headers) {
        return call("POST", "/api/registrations/" + id + "/cancel", token, null, headers);
    }

    private java.util.Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT status, version, waitlist_seq FROM registration WHERE id = ?").param(id).query()
                .singleRow();
    }

    /** Linhas da outbox de uma inscrição, na ordem de gravação. */
    private List<JsonNode> eventsOf(UUID id) {
        var all = new ArrayList<JsonNode>();
        for (var type : new String[] {"registration.created.v1", "registration.confirmed.v1",
            "registration.promoted.v1", "registration.cancelled.v1"}) {
            all.addAll(outboxEnvelopes(type));
        }
        var ids = jdbc.sql("SELECT message_id FROM outbox WHERE aggregate_id = ? ORDER BY id").param(id.toString())
                .query(String.class).list();
        return ids.stream().map(m -> all.stream().filter(e -> e.get("messageId").asString().equals(m))
                .findFirst().orElseThrow()).toList();
    }

    private static String mdc(JsonNode line, String key) {
        var nested = line.path("mdc").path(key).asString();
        return nested.isEmpty() ? line.path(key).asString() : nested;
    }

    private long count(String type) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE type = ?").param(type).query(Long.class).single();
    }

    @Test
    void cancellingAConfirmedRegistrationPromotesTheFirstOfTheQueue(CapturedOutput out) {
        var activity = replicateActivity(1, "0.00", true);
        var confirmed = registered(token("participant"), activity, "CONFIRMED");
        var first = registered(Participants.token(0), activity, "WAITLISTED");
        var second = registered(Participants.token(1), activity, "WAITLISTED");
        var third = registered(Participants.token(2), activity, "WAITLISTED");
        var correlation = UUID.randomUUID().toString();

        assertThat(cancel(token("participant"), confirmed, "X-Correlation-Id", correlation).status()).isEqualTo(200);

        var availability = call("GET", "/api/activities/" + activity + "/availability", token("participant"), null).json();
        assertThat(availability.get("reserved").asInt()).isEqualTo(1);
        assertThat(availability.get("capacity").asInt()).isEqualTo(1);
        var promoted = row(first);
        assertThat(promoted.get("status")).isEqualTo("CONFIRMED");
        assertThat(promoted.get("version")).isEqualTo(3L);
        assertThat(promoted.get("waitlist_seq")).isNull();
        assertThat(queue(activity)).containsExactly(second, third);

        var cancelledId = jdbc.sql("SELECT id FROM outbox WHERE type = 'registration.cancelled.v1'").query(Long.class)
                .single();
        var events = eventsOf(first);
        assertThat(events).extracting(e -> e.get("type").asString())
                .containsExactly("registration.created.v1", "registration.promoted.v1", "registration.confirmed.v1");
        var promotedEvent = events.get(1);
        var confirmedEvent = events.get(2);
        ContractValidators.assertValidEvent("registration.promoted.v1", promotedEvent);
        ContractValidators.assertValidEvent("registration.confirmed.v1", confirmedEvent);
        ContractValidators.assertValidEvent("registration.cancelled.v1", eventsOf(confirmed).getLast());
        assertThat(promotedEvent.get("payload").get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(promotedEvent.get("aggregateVersion").asLong()).isEqualTo(2L);
        assertThat(confirmedEvent.get("aggregateVersion").asLong()).isEqualTo(3L);
        assertThat(promotedEvent.get("correlationId").asString()).isEqualTo(correlation);
        assertThat(confirmedEvent.get("correlationId").asString()).isEqualTo(correlation);
        var promotedRowId = jdbc.sql("SELECT id FROM outbox WHERE type = 'registration.promoted.v1'").query(Long.class)
                .single();
        assertThat(cancelledId).isLessThan(promotedRowId);

        var lines = out.getOut().lines().filter(l -> l.startsWith("{")).map(JSON::readTree).toList();
        assertThat(lines).anyMatch(l -> l.path("message").asString().contains("Promovida da lista de espera")
                && first.toString().equals(mdc(l, "registrationId")) && correlation.equals(mdc(l, "correlationId")));
    }

    @Test
    void mCancellationsPromoteTheFirstMInArrivalOrder() {
        var activity = replicateActivity(2, "0.00", true);
        var a = registered(token("participant"), activity, "CONFIRMED");
        var b = registered(Participants.token(0), activity, "CONFIRMED");
        var q1 = registered(Participants.token(1), activity, "WAITLISTED");
        var q2 = registered(Participants.token(2), activity, "WAITLISTED");
        var q3 = registered(Participants.token(3), activity, "WAITLISTED");

        cancel(token("participant"), a);
        cancel(Participants.token(0), b);

        assertThat(row(q1).get("status")).isEqualTo("CONFIRMED");
        assertThat(row(q2).get("status")).isEqualTo("CONFIRMED");
        assertThat(queue(activity)).containsExactly(q3);
        assertThat(reserved(activity)).isEqualTo(2);
        assertThat(count("registration.promoted.v1")).isEqualTo(2L);
    }

    @Test
    void withAnEmptyQueueTheCancellationOnlyReleasesTheSeat() {
        var activity = replicateActivity(2, "0.00", true);
        var a = registered(token("participant"), activity, "CONFIRMED");

        cancel(token("participant"), a);

        assertThat(reserved(activity)).isZero();
        assertThat(count("registration.promoted.v1")).isZero();
    }

    @Test
    void cancellingWaitlistedRegistrationsOnlyRemovesThemFromTheQueue() {
        var activity = replicateActivity(1, "0.00", true);
        registered(token("participant"), activity, "CONFIRMED");
        var q = new ArrayList<UUID>();
        for (int i = 0; i < 5; i++) {
            q.add(registered(Participants.token(i), activity, "WAITLISTED"));
        }

        for (int i : new int[] {0, 2, 4}) {
            assertThat(cancel(Participants.token(i), q.get(i)).json().get("status").asString()).isEqualTo("CANCELLED");
            var r = row(q.get(i));
            assertThat(r.get("status")).isEqualTo("CANCELLED");
            assertThat(r.get("waitlist_seq")).isNull();
            assertThat(r.get("version")).isEqualTo(2L);
            var cancelled = eventsOf(q.get(i)).getLast();
            assertThat(cancelled.get("type").asString()).isEqualTo("registration.cancelled.v1");
            assertThat(cancelled.get("aggregateVersion").asLong()).isEqualTo(2L);
            ContractValidators.assertValidEvent("registration.cancelled.v1", cancelled);
        }

        assertThat(queue(activity)).containsExactly(q.get(1), q.get(3));
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(count("registration.promoted.v1")).isZero();
    }

    @Test
    void repeatingThePromotedRequestReturnsItConfirmedWithoutNewEvents() {
        var activity = replicateActivity(1, "0.00", true);
        var confirmed = registered(token("participant"), activity, "CONFIRMED");
        var waiting = register(Participants.token(0), activity, "k-promoted");
        cancel(token("participant"), confirmed);
        var events = jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();

        var again = register(Participants.token(0), activity, "k-promoted");

        assertThat(again.status()).isEqualTo(201);
        assertThat(again.json().get("id").asString()).isEqualTo(waiting.json().get("id").asString());
        assertThat(again.json().get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isEqualTo(events);
    }

    @Test
    void afterTheActivityStartsNobodyIsPromoted() {
        var activity = replicateActivity(1, "0.00", true);
        registered(token("participant"), activity, "CONFIRMED");
        var waiting = registered(Participants.token(0), activity, "WAITLISTED");
        // vaga livre com fila, só alcançável por fora: a promoção é que tem de recusar depois do início
        jdbc.sql("UPDATE registration SET status = 'CANCELLED' WHERE activity_id = ? AND status = 'CONFIRMED'")
                .param(activity).update();
        jdbc.sql("UPDATE activity_capacity SET reserved = 0 WHERE activity_id = ?").param(activity).update();
        startActivityNow(activity);

        var promoted = tx.execute(s -> promotion.promote(activity));

        assertThat(promoted).isEmpty();
        assertThat(queue(activity)).containsExactly(waiting);
        assertThat(reserved(activity)).isZero();
    }
}
