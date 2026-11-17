package eventhub.payments.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/**
 * US2, T06 (FR-007, FR-009): vencimento e recusa de cartão só depois de o provedor não informar a cobrança como paga;
 * a cobrança é removida na mesma operação que registra o resultado e `payment.rejected.v1`; falha do provedor é 502.
 */
@ExtendWith(OutputCaptureExtension.class)
class WebhookRejectionIT extends IntegrationTestBase {

    private Response send(String body) {
        var res = webhook(body);
        ContractValidators.assertValidResponse("POST", "/api/webhooks/asaas", res.status(), res.contentType(), res.body());
        return res;
    }

    private String result(String eventId) {
        return jdbc.sql("SELECT result FROM webhook_event WHERE event_id = ?").param(eventId).query(String.class)
                .optional().orElse(null);
    }

    private boolean removedInStub(String asaasId) {
        for (var p : STUB.state().path("payments")) {
            if (p.path("id").asString().equals(asaasId)) {
                return p.path("deleted").asBoolean();
            }
        }
        return false;
    }

    private void rejectedWith(String eventType, String status, String reason) {
        var payment = chargeCreated("50.00");
        var eventId = "evt_" + UUID.randomUUID();

        assertThat(send(webhookEvent(eventId, eventType, payment.asaasPaymentId())).status()).isEqualTo(200);

        assertThat(result(eventId)).isEqualTo(status);
        var row = jdbc.sql("""
                SELECT status, failure_reason, charge_removed_at IS NOT NULL AS removed, version FROM payment WHERE id = ?
                """).param(payment.id()).query().singleRow();
        assertThat(row.get("status")).isEqualTo(status);
        assertThat(row.get("failure_reason")).isEqualTo(reason);
        assertThat(row.get("removed")).isEqualTo(true);
        assertThat(removedInStub(payment.asaasPaymentId())).isTrue();
        var rejected = outboxEnvelopes("payment.rejected.v1").stream()
                .filter(e -> e.get("aggregateId").asString().equals(payment.id().toString())).toList();
        assertThat(rejected).hasSize(1);
        ContractValidators.assertValidEvent("payment.rejected.v1", rejected.get(0));
        assertThat(rejected.get(0).get("aggregateVersion").asLong()).isEqualTo((Long) row.get("version"));
        assertThat(rejected.get(0).get("correlationId").asString()).isEqualTo(payment.correlationId().toString());
        assertThat(rejected.get(0).get("payload").get("reason").asString()).isEqualTo(reason);
        assertThat(rejected.get(0).get("payload").get("registrationId").asString())
                .isEqualTo(payment.registrationId().toString());
    }

    @Test
    void aRefusedCardRejectsThePaymentAndRemovesTheCharge() {
        rejectedWith("PAYMENT_CREDIT_CARD_CAPTURE_REFUSED", "REJECTED", "REFUSED");
    }

    @Test
    void anOverdueChargeExpiresThePaymentAndRemovesTheCharge() {
        rejectedWith("PAYMENT_OVERDUE", "EXPIRED", "EXPIRED");
    }

    @Test
    void aChargeThePayerAlreadyPaidIsNotRejected(CapturedOutput output) {
        for (var paid : new String[] {"CONFIRMED", "RECEIVED"}) {
            var payment = chargeCreated("50.00");
            STUB.setCharge(payment.asaasPaymentId(), paid, new BigDecimal("49.00"));
            var eventId = "evt_" + UUID.randomUUID();

            assertThat(send(webhookEvent(eventId, "PAYMENT_OVERDUE", payment.asaasPaymentId())).status()).isEqualTo(200);

            assertThat(result(eventId)).as("só o estado decide, sem comparar valor").isEqualTo("NOT_APPLIED");
            assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("CHARGE_CREATED");
            assertThat(STUB.requests("DELETE")).isZero();
        }
        assertThat(outboxEnvelopes("payment.rejected.v1")).isEmpty();
        assertThat(output.getAll()).contains("webhook_not_applied");
    }

    @Test
    void aChargeTheProviderNoLongerFindsIsNotApplied(CapturedOutput output) throws Exception {
        var payment = chargeCreated("50.00");
        java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                STUB.baseUrl() + "/payments/" + payment.asaasPaymentId())).header("access_token", API_KEY).DELETE()
                .build(), java.net.http.HttpResponse.BodyHandlers.discarding());

        assertThat(send(webhookEvent("evt_gone", "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED", payment.asaasPaymentId()))
                .status()).isEqualTo(200);

        assertThat(result("evt_gone")).isEqualTo("NOT_APPLIED");
        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("CHARGE_CREATED");
        assertThat(output.getAll()).contains("webhook_not_applied").contains("NOT_FOUND");
    }

    @Test
    void aProviderFailureInTheCheckOrTheRemovalIs502WithNothingSaved() {
        var payment = chargeCreated("50.00");
        var body = webhookEvent("evt_fail", "PAYMENT_OVERDUE", payment.asaasPaymentId());

        STUB.failNext("GET /v3/payments/", 500);
        assertThat(send(body).status()).isEqualTo(502);
        STUB.delayNext("GET /v3/payments/", Duration.ofSeconds(4));
        assertThat(send(body).status()).isEqualTo(502);
        STUB.failNext("DELETE /v3/payments/", 500);
        assertThat(send(body).status()).isEqualTo(502);
        assertThat(result("evt_fail")).isNull();
        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("CHARGE_CREATED");
        assertThat(outboxEnvelopes("payment.rejected.v1")).isEmpty();

        assertThat(send(body).status()).as("o reenvio do mesmo evento é processado").isEqualTo(200);
        assertThat(result("evt_fail")).isEqualTo("EXPIRED");
    }

    @Test
    void aPaymentNotChargeCreatedIsLeftAloneWithoutAskingTheProvider() {
        var payment = chargeCreated("50.00");
        jdbc.sql("UPDATE payment SET status = 'CANCELLED' WHERE id = ?").param(payment.id()).update();

        assertThat(send(webhookEvent("evt_cancelled", "PAYMENT_OVERDUE", payment.asaasPaymentId())).status())
                .isEqualTo(200);

        assertThat(result("evt_cancelled")).isEqualTo("NO_EFFECT");
        assertThat(STUB.requests("GET /v3/payments/")).isZero();
        assertThat(outboxEnvelopes("payment.rejected.v1")).isEmpty();
    }

    @Test
    void aRepeatedEventHasNoNewEffect() {
        var payment = chargeCreated("50.00");
        var body = webhookEvent("evt_twice", "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED", payment.asaasPaymentId());

        assertThat(send(body).status()).isEqualTo(200);
        assertThat(send(body).status()).isEqualTo(200);

        assertThat(outboxEnvelopes("payment.rejected.v1")).hasSize(1);
        assertThat(STUB.requests("DELETE")).isEqualTo(1);
    }

    @Test
    void overdueAndRefusalWithoutTheChargeIdAre400() {
        for (var type : new String[] {"PAYMENT_OVERDUE", "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED"}) {
            var res = send("{\"id\":\"evt_" + type + "\",\"event\":\"" + type + "\"}");
            assertThat(res.status()).as(type).isEqualTo(400);
        }
    }
}
