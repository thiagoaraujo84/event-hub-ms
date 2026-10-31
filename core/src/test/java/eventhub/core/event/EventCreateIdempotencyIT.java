package eventhub.core.event;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EventCreateIdempotencyIT extends EventFixtures {

    private static final String URL = "/api/organizations/" + DEMO + "/events";

    private long count() {
        return jdbc.sql("SELECT count(*) FROM event").query(Long.class).single();
    }

    @Test
    void sameKeySameBodyReplaysOriginal() {
        var a = call("POST", URL, token("organizer"), eventJson("A"), "Idempotency-Key", "key-1");
        var b = call("POST", URL, token("organizer"), eventJson("A"), "Idempotency-Key", "key-1");
        assertThat(a.status()).isEqualTo(201);
        assertThat(b.status()).isEqualTo(201);
        assertThat(b.json()).isEqualTo(a.json());
        assertThat(b.header("Location")).isEqualTo(a.header("Location"));
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentBodyIs422() {
        call("POST", URL, token("organizer"), eventJson("A"), "Idempotency-Key", "key-2");
        var res = call("POST", URL, token("organizer"), eventJson("B"), "Idempotency-Key", "key-2");
        assertThat(res.status()).isEqualTo(422);
        assertThat(res.json().get("type").asString()).endsWith("/problems/idempotency-key-reuse");
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void withoutKeyTwoEventsAreCreated() {
        call("POST", URL, token("organizer"), eventJson("A"));
        call("POST", URL, token("organizer"), eventJson("A"));
        assertThat(count()).isEqualTo(2);
    }

    @Test
    void validationErrorDoesNotConsumeKey() {
        var bad = call("POST", URL, token("organizer"), "{\"title\":\"\",\"description\":\"d\",\"startsAt\":\"2027-03-10T09:00:00Z\",\"endsAt\":\"2027-03-11T09:00:00Z\"}",
                "Idempotency-Key", "key-3");
        assertThat(bad.status()).isEqualTo(400);
        assertThat(call("POST", URL, token("organizer"), eventJson("A"), "Idempotency-Key", "key-3").status()).isEqualTo(201);
    }

    @Test
    void replayAfterLosingMembershipIs403() {
        call("POST", URL, token("organizer"), eventJson("A"), "Idempotency-Key", "key-4");
        jdbc.sql("UPDATE organization_member SET user_id = '00000000-0000-4000-8000-0000000000ff' WHERE organization_id = ?::uuid")
                .param(DEMO).update();
        try {
            assertThat(call("POST", URL, token("organizer"), eventJson("A"), "Idempotency-Key", "key-4").status()).isEqualTo(403);
        } finally {
            jdbc.sql("UPDATE organization_member SET user_id = '00000000-0000-4000-8000-000000000002' WHERE organization_id = ?::uuid")
                    .param(DEMO).update();
        }
    }
}
