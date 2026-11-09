package eventhub.core.event;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EventPeriodConflictIT extends EventFixtures {

    private static String period(String from, String to) {
        return "{\"title\":\"t\",\"description\":\"d\",\"startsAt\":\"" + from + "\",\"endsAt\":\"" + to + "\"}";
    }

    @Test
    void periodThatExcludesActivityIs400WithFieldError() {
        var id = createEvent("organizer", DEMO, "P");
        insertActivity(id, "2027-03-11T10:00:00Z", "2027-03-11T11:00:00Z", "DRAFT");

        var res = call("PUT", "/api/events/" + id, token("organizer"), period("2027-03-12T00:00:00Z", "2027-03-13T00:00:00Z"));
        assertThat(res.status()).isEqualTo(400);
        assertThat(res.json().get("type").asString()).endsWith("/problems/event-period-conflict");
        assertThat(res.json().get("errors").size()).isPositive();

        assertThat(call("PUT", "/api/events/" + id, token("organizer"), period("2027-03-11T00:00:00Z", "2027-03-12T00:00:00Z")).status())
                .isEqualTo(200);
    }

    @Test
    void cancelledActivityDoesNotBlockPeriodChange() {
        var id = createEvent("organizer", DEMO, "P");
        insertActivity(id, "2027-03-11T10:00:00Z", "2027-03-11T11:00:00Z", "CANCELLED");
        assertThat(call("PUT", "/api/events/" + id, token("organizer"), period("2027-03-12T00:00:00Z", "2027-03-13T00:00:00Z")).status())
                .isEqualTo(200);
    }

    @Test
    void cancelledEventIs409ForMemberEditAndStillReadable() {
        var id = createPublishedEvent("organizer", DEMO, "C");
        forceStatus("event", id, "CANCELLED");
        var res = call("PUT", "/api/events/" + id, token("organizer"), eventJson("x"));
        assertThat(res.status()).isEqualTo(409);
        assertThat(res.json().get("type").asString()).endsWith("/problems/event-cancelled");
        assertThat(call("GET", "/api/events/" + id, token("organizer"), null).status()).isEqualTo(200);
        assertThat(call("GET", "/api/events/" + id, token("participant"), null).status()).isEqualTo(404);
        assertThat(call("GET", "/api/events/" + id, token("organizer2"), null).status()).isEqualTo(404);
    }
}
