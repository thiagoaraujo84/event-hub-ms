package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

class RegistrationQueryIT extends IntegrationTestBase {

    private String register(String token, UUID activityId) {
        var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.status()).isEqualTo(201);
        return res.json().get("id").asString();
    }

    @Test
    void theOwnerReadsTheRegistration() {
        var activity = replicateActivity(5, "0.00");
        var id = register(token("participant"), activity);

        var res = call("GET", "/api/registrations/" + id, token("participant"), null);

        assertThat(res.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("GET", "/api/registrations/" + id, 200, "application/json", res.body());
        assertThat(res.json().get("id").asString()).isEqualTo(id);
        assertThat(res.json().get("activityId").asString()).isEqualTo(activity.toString());
        assertThat(res.json().get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(res.json().get("createdAt").asString()).isNotBlank();
    }

    @Test
    void anyoneElseGetsTheSame404AsForAnUnknownId() {
        var activity = replicateActivity(5, "0.00");
        var id = register(token("participant"), activity);

        var others = new String[] {Participants.token(0), token("organizer"), token("admin")};
        for (var token : others) {
            var res = call("GET", "/api/registrations/" + id, token, null);
            assertThat(res.status()).isEqualTo(404);
            assertThat(res.json().get("type").asString()).endsWith("/not-found");
        }
        var unknown = call("GET", "/api/registrations/" + UUID.randomUUID(), token("participant"), null);
        assertThat(unknown.status()).isEqualTo(404);
        ContractValidators.assertValidResponse("GET", "/api/registrations/" + id, 404, "application/problem+json",
                unknown.body());
    }

    @Test
    void aNonUuidIdIs400() {
        var res = call("GET", "/api/registrations/nao-e-uuid", token("participant"), null);
        assertThat(res.status()).isEqualTo(400);
        assertThat(res.json().get("type").asString()).endsWith("/validation");
    }

    @Test
    void theListHoldsOnlyTheOwnRegistrationsNewestFirst() throws Exception {
        var a = replicateActivity(5, "0.00");
        var b = replicateActivity(5, "0.00");
        var first = register(token("participant"), a);
        Thread.sleep(20);
        var second = register(token("participant"), b);
        register(Participants.token(0), a);

        var res = call("GET", "/api/registrations", token("participant"), null);

        assertThat(res.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("GET", "/api/registrations", 200, "application/json", res.body());
        assertThat(res.json().size()).isEqualTo(2);
        assertThat(res.json().get(0).get("id").asString()).isEqualTo(second);
        assertThat(res.json().get(1).get("id").asString()).isEqualTo(first);
    }

    @Test
    void expiresAtAppearsOnlyWhilePendingPayment() {
        var paid = replicateActivity(5, "50.00");
        var free = replicateActivity(5, "0.00");
        var pending = register(token("participant"), paid);
        var confirmed = register(token("participant"), free);

        var one = call("GET", "/api/registrations/" + pending, token("participant"), null);
        ContractValidators.assertValidResponse("GET", "/api/registrations/" + pending, 200, "application/json", one.body());
        assertThat(one.json().get("status").asString()).isEqualTo("PENDING_PAYMENT");
        assertThat(one.json().get("expiresAt").asString()).isNotBlank();
        assertThat(call("GET", "/api/registrations/" + confirmed, token("participant"), null).json().has("expiresAt"))
                .isFalse();

        var list = call("GET", "/api/registrations", token("participant"), null);
        ContractValidators.assertValidResponse("GET", "/api/registrations", 200, "application/json", list.body());
        for (var item : list.json()) {
            assertThat(item.has("expiresAt")).as(item.toString())
                    .isEqualTo("PENDING_PAYMENT".equals(item.get("status").asString()));
        }

        jdbc.sql("UPDATE registration SET status = 'CANCELLED' WHERE id = ?::uuid").param(pending).update();
        assertThat(call("GET", "/api/registrations/" + pending, token("participant"), null).json().has("expiresAt"))
                .as("o prazo fica gravado, mas só aparece em PENDING_PAYMENT").isFalse();
    }

    @Test
    void theListIsEmptyWhenThereAreNone() {
        for (var user : new String[] {"organizer", "admin"}) {
            var res = call("GET", "/api/registrations", token(user), null);
            assertThat(res.status()).as(user).isEqualTo(200);
            assertThat(res.json().size()).as(user).isZero();
        }
    }
}
