package eventhub.core.activity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.core.event.EventFixtures;
import eventhub.core.support.ContractValidators;

class ActivityLifecycleIT extends EventFixtures {

    @Test
    void createPublishEditFlow() {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var res = call("POST", "/api/events/" + event + "/activities", token("organizer"), activityJson("Palestra", "25.50", 30));
        assertThat(res.status()).isEqualTo(201);
        ContractValidators.assertValidResponse("POST", "/api/events/" + event + "/activities", 201, "application/json", res.body());
        assertThat(res.json().get("status").asString()).isEqualTo("DRAFT");
        assertThat(res.json().get("price").asString()).isEqualTo("25.50");
        var id = res.json().get("activityId").asString();
        assertThat(res.header("Location")).endsWith("/api/activities/" + id);

        assertThat(call("PUT", "/api/activities/" + id, token("organizer"), activityJson("Palestra 2", "25.50", 30)).status()).isEqualTo(200);
        assertThat(outboxEnvelopes("activity.updated.v1")).isEmpty();

        var pub = call("POST", "/api/activities/" + id + "/publish", token("organizer"), null);
        assertThat(pub.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("POST", "/api/activities/" + id + "/publish", 200, "application/json", pub.body());
        var published = outboxEnvelopes("activity.published.v1");
        assertThat(published).hasSize(1);
        ContractValidators.assertValidEvent("activity.published.v1", published.get(0));
        assertThat(published.get(0).get("payload").get("price").asString()).isEqualTo("25.50");
        assertThat(published.get(0).get("payload").get("organizationId").asString()).isEqualTo(DEMO);

        call("POST", "/api/activities/" + id + "/publish", token("organizer"), null);
        assertThat(outboxEnvelopes("activity.published.v1")).hasSize(1);

        var edit = call("PUT", "/api/activities/" + id, token("organizer"), activityJson("Palestra 2", "25.50", 5));
        assertThat(edit.status()).isEqualTo(200);
        var updated = outboxEnvelopes("activity.updated.v1");
        assertThat(updated).hasSize(1);
        ContractValidators.assertValidEvent("activity.updated.v1", updated.get(0));
        assertThat(updated.get(0).get("aggregateVersion").asLong()).isGreaterThan(published.get(0).get("aggregateVersion").asLong());
        assertThat(updated.get(0).get("payload").get("capacity").asInt()).isEqualTo(5);
    }

    @Test
    void publishInDraftEventIs409() {
        var event = createEvent("organizer", DEMO, "E");
        var id = createActivity("organizer", event, "A");
        var res = call("POST", "/api/activities/" + id + "/publish", token("organizer"), null);
        assertThat(res.status()).isEqualTo(409);
        assertThat(res.json().get("type").asString()).endsWith("/problems/event-not-published");
    }

    @Test
    void cancelledStatesAre409() {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var id = createActivity("organizer", event, "A");
        forceStatus("activity", id, "CANCELLED");
        assertThat(call("PUT", "/api/activities/" + id, token("organizer"), activityJson("A", "1.00", 5)).status()).isEqualTo(409);
        assertThat(call("POST", "/api/activities/" + id + "/publish", token("organizer"), null).status()).isEqualTo(409);

        forceStatus("event", event, "CANCELLED");
        var res = call("POST", "/api/events/" + event + "/activities", token("organizer"), activityJson("B", "1.00", 5));
        assertThat(res.status()).isEqualTo(409);
        assertThat(res.json().get("type").asString()).endsWith("/problems/event-cancelled");
    }

    @Test
    void capacityBelowOccupiedIsAccepted() {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var id = createActivity("organizer", event, "A");
        assertThat(call("PUT", "/api/activities/" + id, token("organizer"), activityJson("A", "25.50", 1)).status()).isEqualTo(200);
    }

    @Test
    void invalidInputs() {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var url = "/api/events/" + event + "/activities";
        var withEventId = activityJson("A", "1.00", 5).replace("{", "{\"eventId\":\"" + UUID.randomUUID() + "\",");
        assertThat(call("POST", url, token("organizer"), withEventId).status()).isEqualTo(400);
        assertThat(call("PUT", "/api/activities/nope", token("organizer"), activityJson("A", "1.00", 5)).status()).isEqualTo(400);
        var bad = call("POST", url, token("organizer"), activityJson("A", "1.00", 0));
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.json().get("errors").get(0).get("field").asString()).isEqualTo("capacity");
        assertThat(jdbc.sql("SELECT count(*) FROM activity").query(Long.class).single()).isZero();
    }

    @Test
    void lockedFieldsAfterOpeningAreRejectedAsAWhole() {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var id = createActivity("organizer", event, "A");
        call("POST", "/api/activities/" + id + "/publish", token("organizer"), null);
        // abre as inscrições no passado (a janela de seed é futura; força para testar a trava com relógio real)
        jdbc.sql("UPDATE activity SET registration_opens_at = now() - interval '1 day' WHERE id = ?")
                .param(UUID.fromString(id)).update();

        var mixed = call("PUT", "/api/activities/" + id, token("organizer"),
                activityJson("Outro título", "25.50", 99).replace("2027-01-01T00:00:00Z", "2026-01-01T00:00:00Z"));
        assertThat(mixed.status()).isEqualTo(409);
        assertThat(mixed.json().get("type").asString()).endsWith("/problems/activity-registration-open");
        assertThat(mixed.json().get("errors").size()).isPositive();
        assertThat(jdbc.sql("SELECT capacity FROM activity WHERE id = ?").param(UUID.fromString(id)).query(Integer.class).single())
                .isEqualTo(30);
    }
}
