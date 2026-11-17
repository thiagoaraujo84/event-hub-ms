package eventhub.payments.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/** US4, T05: o webhook é a única rota sem JWT; sem o token certo, nada acontece (401 antes de ler o corpo). */
@ExtendWith(OutputCaptureExtension.class)
class WebhookSecurityIT extends IntegrationTestBase {

    private void assertNothingPersisted() {
        assertThat(jdbc.sql("SELECT count(*) FROM webhook_event").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM payment WHERE status = 'APPROVED'").query(Long.class).single()).isZero();
    }

    @Test
    void aMissingEmptyShortOrWrongTokenIs401WithoutEffect(CapturedOutput output) {
        var registration = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());
        var charge = awaitPaymentStatus(registration, "CHARGE_CREATED").asaasPaymentId();
        var body = webhookEvent("evt_forged", "PAYMENT_CONFIRMED", charge);
        var wrong = "forjado-" + UUID.randomUUID();

        var responses = new java.util.ArrayList<Response>();
        responses.add(call("POST", "/api/webhooks/asaas", null, body));
        responses.add(call("POST", "/api/webhooks/asaas", null, body, "asaas-access-token", ""));
        responses.add(call("POST", "/api/webhooks/asaas", null, body, "asaas-access-token", "curto"));
        responses.add(call("POST", "/api/webhooks/asaas", null, body, "asaas-access-token", wrong));
        responses.add(call("POST", "/api/webhooks/asaas", null, body, "asaas-access-token", WEBHOOK_TOKEN + "x"));

        for (var res : responses) {
            assertThat(res.status()).isEqualTo(401);
            assertThat(res.json().path("type").asString()).endsWith("/unauthorized");
            ContractValidators.assertValidResponse("POST", "/api/webhooks/asaas", res.status(), res.contentType(),
                    res.body());
        }
        assertNothingPersisted();
        assertThat(payment(registration).orElseThrow().status()).isEqualTo("CHARGE_CREATED");
        assertThat(output.getAll()).contains("webhook_unauthorized").doesNotContain(wrong);
    }

    @Test
    void theTokenIsCheckedBeforeTheBody() {
        var res = call("POST", "/api/webhooks/asaas", null, "{ isto nao e json", "asaas-access-token", "errado");

        assertThat(res.status()).isEqualTo(401);
        assertNothingPersisted();
    }

    @Test
    void otherMethodsOnTheWebhookPathStillRequireAJwt() {
        assertThat(call("GET", "/api/webhooks/asaas", null, null, "asaas-access-token", WEBHOOK_TOKEN).status())
                .isEqualTo(401);
    }
}
