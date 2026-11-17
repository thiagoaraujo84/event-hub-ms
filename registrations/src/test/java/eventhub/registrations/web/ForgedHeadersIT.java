package eventhub.registrations.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** FR-023: cabeçalhos de identidade vindos do cliente nunca são lidos. */
class ForgedHeadersIT extends IntegrationTestBase {

    private static final String FORGED_ID = "00000000-0000-4000-8000-0000000000ff";
    private static final String[] FORGED = {"X-User-Id", FORGED_ID, "X-Participant-Id", FORGED_ID, "X-Roles", "PARTICIPANT"};

    private static String[] with(String... more) {
        var all = new String[FORGED.length + more.length];
        System.arraycopy(FORGED, 0, all, 0, FORGED.length);
        System.arraycopy(more, 0, all, FORGED.length, more.length);
        return all;
    }

    @Test
    void forgedIdentityHeadersWithoutATokenIs401() {
        var activity = replicateActivity(5, "0.00");
        assertThat(call("GET", "/api/registrations", null, null, FORGED).status()).isEqualTo(401);
        assertThat(call("POST", "/api/registrations", null, "{\"activityId\":\"" + activity + "\"}",
                with("Idempotency-Key", "k-forged")).status()).isEqualTo(401);
        assertThat(jdbc.sql("SELECT count(*) FROM registration").query(Long.class).single()).isZero();
    }

    @Test
    void forgedHeadersDoNotChangeWhoIsRegistered() {
        var activity = replicateActivity(5, "0.00");

        var res = call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                with("Idempotency-Key", "k-real"));

        assertThat(res.status()).isEqualTo(201);
        var registered = jdbc.sql("SELECT participant_id FROM registration WHERE id = ?")
                .param(UUID.fromString(res.json().get("id").asString())).query(UUID.class).single();
        assertThat(registered).isEqualTo(UUID.fromString("00000000-0000-4000-8000-000000000001"));
        assertThat(registered).isNotEqualTo(UUID.fromString(FORGED_ID));
    }

    @Test
    void forgedParticipantHeadersDoNotGrantRegistrationsOfSomeoneElse() {
        var activity = replicateActivity(5, "0.00");
        call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-own");

        var res = call("GET", "/api/registrations", token("organizer"), null,
                "X-User-Id", "00000000-0000-4000-8000-000000000001");

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().size()).isZero();
    }

    @Test
    void forgedHeadersDoNotLetAnyoneCancelSomeoneElsesRegistration() {
        var activity = replicateActivity(5, "0.00");
        var own = call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-own");
        var id = own.json().get("id").asString();
        var owner = "00000000-0000-4000-8000-000000000001";

        assertThat(call("POST", "/api/registrations/" + id + "/cancel", null, null, FORGED).status()).isEqualTo(401);
        assertThat(call("POST", "/api/registrations/" + id + "/cancel", Participants.token(0), null,
                "X-User-Id", owner, "X-Participant-Id", owner, "X-Roles", "PARTICIPANT").status()).isEqualTo(404);
        assertThat(jdbc.sql("SELECT status FROM registration WHERE id = ?").param(UUID.fromString(id))
                .query(String.class).single()).isEqualTo("CONFIRMED");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'registration.cancelled.v1'")
                .query(Long.class).single()).isZero();
    }
}
