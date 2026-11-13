package eventhub.payments.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/** US7, T11, T12: a consulta do pagamento exige JWT válido do realm e o papel PARTICIPANT, validados no próprio serviço. */
class SecurityIT extends IntegrationTestBase {

    private Response query(String token) {
        var path = "/api/registrations/" + UUID.randomUUID() + "/payment";
        var res = call("GET", path, token, null);
        ContractValidators.assertValidResponse("GET", path, res.status(), res.contentType(), res.body());
        return res;
    }

    @Test
    void withoutOrWithAnInvalidTokenIs401() throws Exception {
        assertThat(query(null).status()).isEqualTo(401);
        assertThat(query("nao.e.jwt").status()).isEqualTo(401);
        assertThat(query(tokenFromOtherRealm()).status()).isEqualTo(401);
        assertThat(query(null).json().path("type").asString()).endsWith("/unauthorized");
    }

    @Test
    void organizerAndAdminAre403() {
        assertThat(query(token("organizer")).status()).isEqualTo(403);
        assertThat(query(token("admin")).status()).isEqualTo(403);
        assertThat(query(token("participant")).status()).isEqualTo(404);
    }

    @Test
    void healthIsPublicAndOtherRoutesNeedAToken() {
        assertThat(call("GET", "/actuator/health", null, null).status()).isEqualTo(200);
        assertThat(call("GET", "/api/payments", null, null).status()).isEqualTo(401);
    }
}
