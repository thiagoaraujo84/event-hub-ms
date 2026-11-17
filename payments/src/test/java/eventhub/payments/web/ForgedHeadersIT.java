package eventhub.payments.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.IntegrationTestBase;

/** T11: cabeçalhos de identidade forjados não mudam quem consulta; vale o `sub` do JWT validado em Pagamentos. */
class ForgedHeadersIT extends IntegrationTestBase {

    @Test
    void forgedIdentityHeadersDoNotOpenSomeoneElsesPayment() {
        var owner = UUID.randomUUID();
        var registration = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO payment (id, registration_id, participant_id, amount, expires_at, status, version, correlation_id)
                VALUES (?, ?, ?, 50.00, now() + interval '10 minutes', 'PENDING_CREATION', 1, ?)
                """).params(UUID.randomUUID(), registration, owner, UUID.randomUUID()).update();
        var path = "/api/registrations/" + registration + "/payment";

        var asParticipant = call("GET", path, token("participant"), null, "X-User-Id", owner.toString(),
                "X-Forwarded-User", owner.toString(), "X-Auth-Request-User", owner.toString());
        var withoutToken = call("GET", path, null, null, "X-User-Id", owner.toString());

        assertThat(asParticipant.status()).isEqualTo(404);
        assertThat(withoutToken.status()).isEqualTo(401);
    }
}
