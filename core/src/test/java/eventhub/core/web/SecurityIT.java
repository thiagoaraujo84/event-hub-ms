package eventhub.core.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import eventhub.core.support.IntegrationTestBase;

class SecurityIT extends IntegrationTestBase {

    private static final String[] PROTECTED = {
        "/api/events", "/api/activities", "/api/me/organizations"
    };

    @Test
    void withoutTokenIs401Problem() {
        for (var path : PROTECTED) {
            var res = call("GET", path, null, null);
            assertThat(res.status()).as(path).isEqualTo(401);
            assertThat(res.header("Content-Type")).contains("application/problem+json");
            assertThat(res.json().get("status").asInt()).isEqualTo(401);
        }
    }

    @Test
    void invalidTokenIs401() {
        assertThat(call("GET", "/api/events", "not.a.jwt", null).status()).isEqualTo(401);
    }

    @Test
    void expiredTokenIs401() throws Exception {
        assertThat(call("GET", "/api/events", expiredToken(), null).status()).isEqualTo(401);
    }

    @Test
    void tokenFromOtherRealmIs401() throws Exception {
        assertThat(call("GET", "/api/events", tokenFromOtherRealm(), null).status()).isEqualTo(401);
    }

    @Test
    void validTokenWithoutAnyRoleIs403EverywhereUnderApi() throws Exception {
        var token = tokenWithoutRoles();
        for (var path : PROTECTED) {
            var res = call("GET", path, token, null);
            assertThat(res.status()).as(path).isEqualTo(403);
            assertThat(res.header("Content-Type")).contains("application/problem+json");
        }
    }

    @Test
    void validTokenWithRoleIsNotRejectedBySecurity() {
        assertThat(call("GET", "/api/me/organizations", token("participant"), null).status()).isNotIn(401, 403);
    }

    @Test
    void healthIsPublicAndMinimal() {
        var res = call("GET", "/actuator/health", null, null);
        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().size()).as(res.body()).isEqualTo(1);
        assertThat(res.json().get("status").asString()).isEqualTo("UP");
    }

    @Test
    void otherActuatorEndpointsAreNotExposed() {
        assertThat(call("GET", "/actuator/env", null, null).status()).isEqualTo(404);
        assertThat(call("GET", "/actuator/metrics", null, null).status()).isEqualTo(404);
    }
}
