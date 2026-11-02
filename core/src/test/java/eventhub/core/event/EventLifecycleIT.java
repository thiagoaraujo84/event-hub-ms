package eventhub.core.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.core.support.ContractValidators;

class EventLifecycleIT extends EventFixtures {

    @Test
    void createPublishAndRepublish() {
        var correlation = UUID.randomUUID().toString();
        var res = call("POST", "/api/organizations/" + DEMO + "/events", token("organizer"), eventJson("Congresso"),
                "X-Correlation-Id", correlation);
        assertThat(res.status()).isEqualTo(201);
        ContractValidators.assertValidResponse("POST", "/api/organizations/" + DEMO + "/events", 201, "application/json", res.body());
        assertThat(res.json().get("status").asString()).isEqualTo("DRAFT");
        assertThat(res.json().get("organizationId").asString()).isEqualTo(DEMO);
        var id = res.json().get("eventId").asString();
        assertThat(res.header("Location")).endsWith("/api/events/" + id);

        var pub = call("POST", "/api/events/" + id + "/publish", token("organizer"), null, "X-Correlation-Id", correlation);
        assertThat(pub.status()).isEqualTo(200);
        assertThat(pub.json().get("status").asString()).isEqualTo("PUBLISHED");
        ContractValidators.assertValidResponse("POST", "/api/events/" + id + "/publish", 200, "application/json", pub.body());

        var events = outboxEnvelopes("event.published.v1");
        assertThat(events).hasSize(1);
        ContractValidators.assertValidEvent("event.published.v1", events.get(0));
        assertThat(events.get(0).get("aggregateId").asString()).isEqualTo(id);
        assertThat(events.get(0).get("correlationId").asString()).isEqualTo(correlation);
        assertThat(events.get(0).get("payload").get("organizationId").asString()).isEqualTo(DEMO);

        assertThat(call("POST", "/api/events/" + id + "/publish", token("organizer"), null).status()).isEqualTo(200);
        assertThat(outboxEnvelopes("event.published.v1")).hasSize(1);
    }

    @Test
    void publishCancelledIs409() {
        var id = createEvent("organizer", DEMO, "X");
        forceStatus("event", id, "CANCELLED");
        assertThat(call("POST", "/api/events/" + id + "/publish", token("organizer"), null).status()).isEqualTo(409);
    }

    @Test
    void editDraftAndPublishedWithoutEvent() {
        var id = createEvent("organizer", DEMO, "Antigo");
        var edited = call("PUT", "/api/events/" + id, token("organizer"), eventJson("Novo"));
        assertThat(edited.status()).isEqualTo(200);
        assertThat(edited.json().get("title").asString()).isEqualTo("Novo");
        call("POST", "/api/events/" + id + "/publish", token("organizer"), null);
        assertThat(call("PUT", "/api/events/" + id, token("organizer"), eventJson("Novo 2")).status()).isEqualTo(200);
        assertThat(outboxEnvelopes("event.published.v1")).hasSize(1);
    }

    @Test
    void otherOrganizationDraftIs404AndPublishedIs403() {
        var draft = createEvent("organizer", DEMO, "Rascunho");
        assertThat(call("PUT", "/api/events/" + draft, token("organizer2"), eventJson("Hack")).status()).isEqualTo(404);
        assertThat(call("POST", "/api/events/" + draft + "/publish", token("organizer2"), null).status()).isEqualTo(404);

        var published = createPublishedEvent("organizer", DEMO, "Publicado");
        assertThat(call("PUT", "/api/events/" + published, token("organizer2"), eventJson("Hack")).status()).isEqualTo(403);
        assertThat(jdbc.sql("SELECT title FROM event WHERE id = ?").param(UUID.fromString(published))
                .query(String.class).single()).isEqualTo("Publicado");
    }

    @Test
    void malformedInputIsRejected() {
        var url = "/api/organizations/" + DEMO + "/events";
        assertThat(call("POST", url, token("organizer"), "{").status()).isEqualTo(400);
        var unknown = call("POST", url, token("organizer"),
                "{\"title\":\"t\",\"description\":\"d\",\"startsAt\":\"2027-03-10T09:00:00Z\",\"endsAt\":\"2027-03-11T09:00:00Z\",\"organizationId\":\"" + OTHER + "\"}");
        assertThat(unknown.status()).isEqualTo(400);
        assertThat(unknown.json().get("type").asString()).endsWith("/problems/validation");
        assertThat(call("POST", url, token("organizer"), eventJson("x"), "Content-Type", "text/plain").status()).isEqualTo(415);
        assertThat(call("GET", "/api/events/not-a-uuid", token("organizer"), null).status()).isEqualTo(400);
        assertThat(call("POST", url, token("organizer"),
                "{\"title\":\"\",\"description\":\"d\",\"startsAt\":\"2027-03-10T09:00:00Z\",\"endsAt\":\"2027-03-09T09:00:00Z\"}")
                .json().get("errors").size()).isEqualTo(2);
    }

    @Test
    void instantsAreReturnedInUtc() {
        var res = call("POST", "/api/organizations/" + DEMO + "/events", token("organizer"),
                "{\"title\":\"t\",\"description\":\"d\",\"startsAt\":\"2027-03-10T09:00:00.123-03:00\",\"endsAt\":\"2027-03-10T10:00:00-03:00\"}");
        assertThat(res.status()).isEqualTo(201);
        assertThat(res.json().get("startsAt").asString()).isEqualTo("2027-03-10T12:00:00.123Z");
        assertThat(res.json().get("endsAt").asString()).isEqualTo("2027-03-10T13:00:00Z");
    }

    @Test
    void createInUnknownOrganizationIs404AndForeignOrganizationIs403() {
        assertThat(call("POST", "/api/organizations/" + UUID.randomUUID() + "/events", token("organizer"), eventJson("x")).status())
                .isEqualTo(404);
        assertThat(call("POST", "/api/organizations/" + DEMO + "/events", token("organizer2"), eventJson("x")).status())
                .isEqualTo(403);
        assertThat(call("POST", "/api/organizations/" + DEMO + "/events", token("participant"), eventJson("x")).status())
                .isEqualTo(403);
    }
}
