package eventhub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GatewaySecurityIT extends GatewayTestBase {

    @BeforeEach
    void clearUpstream() {
        UPSTREAM_PATH.set(null);
    }

    @Test
    void withoutTokenOrInvalidTokenIs401WithoutReachingUpstream() throws Exception {
        assertThat(get("/api/events", null).statusCode()).isEqualTo(401);
        assertThat(get("/api/events", "lixo").statusCode()).isEqualTo(401);
        assertThat(UPSTREAM_PATH.get()).isNull();
    }

    @Test
    void tokenFromOtherRealmIs401() throws Exception {
        var foreign = token("other", "intruder", "pw");
        assertThat(get("/api/events", foreign).statusCode()).isEqualTo(401);
        assertThat(UPSTREAM_PATH.get()).isNull();
    }

    @Test
    void validTokenIsForwardedWithAuthorization() throws Exception {
        var token = token("eventhub", "participant@eventhub.local", PASSWORD);
        var res = get("/api/events", token);
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(UPSTREAM_PATH.get()).isEqualTo("/api/events");
        assertThat(UPSTREAM_HEADERS.get().getFirst("Authorization")).isEqualTo("Bearer " + token);
    }

    @Test
    void actuatorIsNotReachableThroughThePublicRoute() throws Exception {
        var token = token("eventhub", "participant@eventhub.local", PASSWORD);
        assertThat(get("/api/../actuator/env", token).statusCode()).isNotEqualTo(200);
        assertThat(get("/actuator/env", null).statusCode()).isEqualTo(404);
        assertThat(get("/actuator/health", null).statusCode()).isEqualTo(200);
    }
}
