package eventhub.core.activity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import eventhub.core.event.EventFixtures;

class ActivityCreateIdempotencyIT extends EventFixtures {

    @Test
    void replayAndReuse() {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var event2 = createPublishedEvent("organizer", DEMO, "E2");
        var url = "/api/events/" + event + "/activities";
        var a = call("POST", url, token("organizer"), activityJson("A", "1.00", 5), "Idempotency-Key", "ak-1");
        var b = call("POST", url, token("organizer"), activityJson("A", "1.00", 5), "Idempotency-Key", "ak-1");
        assertThat(b.status()).isEqualTo(201);
        assertThat(b.json()).isEqualTo(a.json());
        assertThat(b.header("Location")).isEqualTo(a.header("Location"));
        assertThat(jdbc.sql("SELECT count(*) FROM activity").query(Long.class).single()).isEqualTo(1);

        assertThat(call("POST", url, token("organizer"), activityJson("B", "1.00", 5), "Idempotency-Key", "ak-1").status()).isEqualTo(422);
        assertThat(call("POST", "/api/events/" + event2 + "/activities", token("organizer"), activityJson("A", "1.00", 5),
                "Idempotency-Key", "ak-1").status()).isEqualTo(422);
        assertThat(call("POST", "/api/organizations/" + DEMO + "/events", token("organizer"), eventJson("x"), "Idempotency-Key", "ak-1")
                .status()).isEqualTo(422);
    }
}
