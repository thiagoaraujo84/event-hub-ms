package eventhub.registrations.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.IntegrationTestBase;

class SecurityIT extends IntegrationTestBase {

    private static final String ID = "11111111-1111-4111-8111-111111111111";
    private static final String[][] PROTECTED = {
        {"GET", "/api/registrations"},
        {"GET", "/api/registrations/" + ID},
        {"GET", "/api/activities/" + ID + "/availability"},
        {"POST", "/api/registrations"},
        {"POST", "/api/registrations/" + ID + "/cancel"},
    };

    private Response callProtected(String[] route, String token) {
        var body = route[0].equals("POST") ? "{\"activityId\":\"" + ID + "\"}" : null;
        return call(route[0], route[1], token, body, "Idempotency-Key", "k-1");
    }

    @Test
    void withoutTokenIs401Problem() {
        for (var route : PROTECTED) {
            var res = callProtected(route, null);
            assertThat(res.status()).as(route[1]).isEqualTo(401);
            assertThat(res.header("Content-Type")).contains("application/problem+json");
            assertThat(res.json().get("status").asInt()).isEqualTo(401);
        }
    }

    @Test
    void invalidTokenIs401() {
        for (var route : PROTECTED) {
            assertThat(callProtected(route, "not.a.jwt").status()).as(route[1]).isEqualTo(401);
        }
    }

    @Test
    void expiredTokenIs401() throws Exception {
        var token = expiredToken();
        for (var route : PROTECTED) {
            assertThat(callProtected(route, token).status()).as(route[1]).isEqualTo(401);
        }
    }

    @Test
    void tokenFromOtherRealmIs401() throws Exception {
        var token = tokenFromOtherRealm();
        for (var route : PROTECTED) {
            assertThat(callProtected(route, token).status()).as(route[1]).isEqualTo(401);
        }
    }

    @Test
    void validTokenWithoutAnyRoleIs403OnEveryRoute() throws Exception {
        var token = tokenWithoutRoles();
        for (var route : PROTECTED) {
            var res = callProtected(route, token);
            assertThat(res.status()).as(route[1]).isEqualTo(403);
            assertThat(res.header("Content-Type")).contains("application/problem+json");
        }
    }

    @Test
    void organizerAndAdminCannotRegisterEvenWithInvalidHeaderAndBody() {
        for (var user : new String[] {"organizer", "admin"}) {
            var withBadBody = call("POST", "/api/registrations", token(user), "{ nao e json", "Idempotency-Key", "bad key");
            assertThat(withBadBody.status()).as(user).isEqualTo(403);
            var withBadType = call("POST", "/api/registrations", token(user), "x", "Content-Type", "text/plain");
            assertThat(withBadType.status()).as(user).isEqualTo(403);
        }
    }

    @Test
    void validTokenWithRoleIsNotRejectedBySecurity() {
        for (var user : new String[] {"participant", "organizer", "admin"}) {
            assertThat(call("GET", "/api/registrations", token(user), null).status()).as(user).isNotIn(401, 403);
        }
    }

    @Test
    void responseEchoesTheCorrelationIdAndReplacesInvalidOnes() {
        var id = UUID.randomUUID().toString();
        assertThat(call("GET", "/api/registrations", null, null, "X-Correlation-Id", id).header("X-Correlation-Id"))
                .isEqualTo(id);
        var replaced = call("GET", "/api/registrations", null, null, "X-Correlation-Id", "nao-e-uuid")
                .header("X-Correlation-Id");
        assertThat(UUID.fromString(replaced)).isNotNull();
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
