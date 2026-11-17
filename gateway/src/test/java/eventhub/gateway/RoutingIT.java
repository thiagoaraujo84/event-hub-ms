package eventhub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Precedência das rotas: o pagamento da inscrição e o webhook vão para Pagamentos (antes de `/api/registrations/**`), a
 * disponibilidade e as inscrições para Inscrições, o resto de atividades para o Núcleo.
 */
class RoutingIT extends GatewayTestBase {

    private static final String ID = UUID.randomUUID().toString();

    @BeforeEach
    void clear() {
        UPSTREAM_PATH.set(null);
        REGISTRATIONS_PATH.set(null);
        PAYMENTS_PATH.set(null);
    }

    @Test
    void thePaymentOfARegistrationGoesToPaymentsBeforeTheRegistrationsRoute() throws Exception {
        var token = token();

        assertThat(get("/api/registrations/" + ID + "/payment", token).statusCode()).isEqualTo(200);

        assertThat(PAYMENTS_PATH.get()).isEqualTo("/api/registrations/" + ID + "/payment");
        assertThat(PAYMENTS_HEADERS.get().getFirst("Authorization")).isEqualTo("Bearer " + token);
        assertThat(REGISTRATIONS_PATH.get()).isNull();
    }

    @Test
    void theAsaasWebhookReachesPaymentsWithoutAJwtAndKeepsTheProviderToken() throws Exception {
        assertThat(post("/api/webhooks/asaas", null, "{\"id\":\"evt_1\"}", "asaas-access-token", "token-do-provedor")
                .statusCode()).isEqualTo(200);

        assertThat(PAYMENTS_PATH.get()).isEqualTo("/api/webhooks/asaas");
        assertThat(PAYMENTS_HEADERS.get().getFirst("asaas-access-token")).isEqualTo("token-do-provedor");
    }

    @Test
    void onlyThePostOfTheWebhookSkipsTheJwt() throws Exception {
        assertThat(get("/api/webhooks/asaas", null).statusCode()).isEqualTo(401);
        assertThat(get("/api/registrations/" + ID + "/payment", null).statusCode()).isEqualTo(401);
        assertThat(post("/api/webhooks/asaas/outro", null, "{}").statusCode()).isEqualTo(401);
        assertThat(PAYMENTS_PATH.get()).isNull();
    }

    private String token() throws Exception {
        return token("eventhub", "participant@eventhub.local", PASSWORD);
    }

    @Test
    void availabilityGoesToRegistrationsAndTheRestOfActivitiesToTheNucleus() throws Exception {
        var token = token();

        assertThat(get("/api/activities/" + ID + "/availability", token).statusCode()).isEqualTo(200);
        assertThat(REGISTRATIONS_PATH.get()).isEqualTo("/api/activities/" + ID + "/availability");
        assertThat(UPSTREAM_PATH.get()).isNull();

        REGISTRATIONS_PATH.set(null);
        assertThat(get("/api/activities/" + ID, token).statusCode()).isEqualTo(200);
        assertThat(UPSTREAM_PATH.get()).isEqualTo("/api/activities/" + ID);
        assertThat(REGISTRATIONS_PATH.get()).isNull();

        UPSTREAM_PATH.set(null);
        assertThat(get("/api/activities", token).statusCode()).isEqualTo(200);
        assertThat(UPSTREAM_PATH.get()).isEqualTo("/api/activities");
        assertThat(REGISTRATIONS_PATH.get()).isNull();
    }

    @Test
    void registrationsRoutesGoToRegistrations() throws Exception {
        var token = token();

        assertThat(post("/api/registrations", token, "{\"activityId\":\"" + ID + "\"}", "Idempotency-Key", "k").statusCode())
                .isEqualTo(200);
        assertThat(REGISTRATIONS_PATH.get()).isEqualTo("/api/registrations");

        REGISTRATIONS_PATH.set(null);
        assertThat(get("/api/registrations", token).statusCode()).isEqualTo(200);
        assertThat(REGISTRATIONS_PATH.get()).isEqualTo("/api/registrations");

        REGISTRATIONS_PATH.set(null);
        assertThat(get("/api/registrations/" + ID, token).statusCode()).isEqualTo(200);
        assertThat(REGISTRATIONS_PATH.get()).isEqualTo("/api/registrations/" + ID);
        assertThat(UPSTREAM_PATH.get()).isNull();
    }

    @Test
    void theCancelRouteGoesToRegistrationsWithTokenAndCorrelationId() throws Exception {
        var token = token();
        var correlation = UUID.randomUUID().toString();

        assertThat(post("/api/registrations/" + ID + "/cancel", token, "", "X-Correlation-Id", correlation).statusCode())
                .isEqualTo(200);

        assertThat(REGISTRATIONS_PATH.get()).isEqualTo("/api/registrations/" + ID + "/cancel");
        assertThat(UPSTREAM_PATH.get()).isNull();
        assertThat(REGISTRATIONS_HEADERS.get().getFirst("Authorization")).isEqualTo("Bearer " + token);
        assertThat(REGISTRATIONS_HEADERS.get().getFirst("X-Correlation-Id")).isEqualTo(correlation);
    }

    @Test
    void withoutATokenNeitherUpstreamIsCalled() throws Exception {
        assertThat(get("/api/registrations", null).statusCode()).isEqualTo(401);
        assertThat(post("/api/registrations", null, "{}").statusCode()).isEqualTo(401);
        assertThat(post("/api/registrations/" + ID + "/cancel", null, "").statusCode()).isEqualTo(401);
        assertThat(get("/api/activities/" + ID + "/availability", null).statusCode()).isEqualTo(401);
        assertThat(REGISTRATIONS_PATH.get()).isNull();
        assertThat(UPSTREAM_PATH.get()).isNull();
    }

    @Test
    void theCorrelationIdIsForwardedToRegistrations() throws Exception {
        var token = token();
        var id = UUID.randomUUID().toString();

        get("/api/registrations", token, "X-Correlation-Id", id);
        assertThat(REGISTRATIONS_HEADERS.get().getFirst("X-Correlation-Id")).isEqualTo(id);

        get("/api/registrations", token, "X-Correlation-Id", "nao-e-uuid");
        assertThat(UUID.fromString(REGISTRATIONS_HEADERS.get().getFirst("X-Correlation-Id"))).isNotNull();
    }
}
