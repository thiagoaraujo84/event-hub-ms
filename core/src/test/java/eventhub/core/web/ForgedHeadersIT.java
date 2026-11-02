package eventhub.core.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import eventhub.core.event.EventFixtures;

class ForgedHeadersIT extends EventFixtures {

    private static final String[] FORGED = {"X-User-Id", "00000000-0000-4000-8000-000000000002", "X-Roles", "ORGANIZER"};

    @Test
    void forgedIdentityHeadersWithoutTokenIs401() {
        assertThat(call("GET", "/api/me/organizations", null, null, FORGED).status()).isEqualTo(401);
        assertThat(call("POST", "/api/organizations/" + DEMO + "/events", null, eventJson("x"), FORGED).status()).isEqualTo(401);
    }

    @Test
    void forgedOrganizerHeadersWithParticipantTokenIs403() {
        assertThat(call("POST", "/api/organizations/" + DEMO + "/events", token("participant"), eventJson("x"), FORGED).status())
                .isEqualTo(403);
        assertThat(call("GET", "/api/me/organizations", token("participant"), null, FORGED).json().size()).isZero();
    }
}
