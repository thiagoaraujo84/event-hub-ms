package eventhub.payments.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/**
 * US4, FR-022 e FR-023: repetidos, ignorados, desconhecidos e não confirmados respondem 200 sem efeito; corpo ilegível
 * é 400; falha do provedor é 502 e falha do banco é 500, sem nada persistido, para o provedor reenviar.
 */
@ExtendWith(OutputCaptureExtension.class)
class WebhookEdgeCasesIT extends IntegrationTestBase {

    private Response send(String body) {
        var res = webhook(body);
        ContractValidators.assertValidResponse("POST", "/api/webhooks/asaas", res.status(), res.contentType(), res.body());
        return res;
    }

    private String result(String eventId) {
        return jdbc.sql("SELECT result FROM webhook_event WHERE event_id = ?").param(eventId).query(String.class)
                .optional().orElse(null);
    }

    private long webhookEvents() {
        return jdbc.sql("SELECT count(*) FROM webhook_event").query(Long.class).single();
    }

    @Test
    void aRepeatedEventIs200WithoutASecondApproval() {
        var payment = chargeCreated("50.00");
        STUB.setCharge(payment.asaasPaymentId(), "CONFIRMED", new BigDecimal("50.00"));
        var body = webhookEvent("evt_repeat", "PAYMENT_CONFIRMED", payment.asaasPaymentId());

        assertThat(send(body).status()).isEqualTo(200);
        assertThat(send(body).status()).isEqualTo(200);

        assertThat(outboxEnvelopes("payment.approved.v1")).hasSize(1);
        assertThat(STUB.requests("GET /v3/payments/")).isEqualTo(1);
    }

    @Test
    void anUnhandledTypeIsIgnoredWithoutAskingTheProvider() {
        var payment = chargeCreated("50.00");

        assertThat(send(webhookEvent("evt_created", "PAYMENT_CREATED", payment.asaasPaymentId())).status()).isEqualTo(200);

        assertThat(result("evt_created")).isEqualTo("IGNORED");
        assertThat(STUB.requests("GET /v3")).isZero();
        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("CHARGE_CREATED");
    }

    @Test
    void anUnknownChargeIs200WithAWarning(CapturedOutput output) {
        assertThat(send(webhookEvent("evt_unknown", "PAYMENT_CONFIRMED", "pay_desconhecida")).status()).isEqualTo(200);

        assertThat(result("evt_unknown")).isEqualTo("UNKNOWN_CHARGE");
        assertThat(output.getAll()).contains("webhook_unknown_charge");
    }

    @Test
    void aPaymentNoLongerChargeCreatedIsLeftAlone() {
        // CANCELLED, REJECTED e EXPIRED aceitam a aprovação tardia (S5, WebhookLateApprovalIT); FAILED não tem cobrança
        var payment = chargeCreated("50.00");
        jdbc.sql("UPDATE payment SET status = 'FAILED', failure_reason = 'PROVIDER_UNAVAILABLE' WHERE id = ?")
                .param(payment.id()).update();

        assertThat(send(webhookEvent("evt_late", "PAYMENT_CONFIRMED", payment.asaasPaymentId())).status()).isEqualTo(200);

        assertThat(result("evt_late")).isEqualTo("NO_EFFECT");
        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("FAILED");
        assertThat(outboxEnvelopes("payment.approved.v1")).isEmpty();
    }

    @Test
    void theWebhookAloneNeverApprovesAChargeTheProviderDoesNotConfirm(CapturedOutput output) throws Exception {
        var unpaid = chargeCreated("50.00");
        var otherValue = chargeCreated("50.00");
        STUB.setCharge(otherValue.asaasPaymentId(), "CONFIRMED", new BigDecimal("49.99"));
        var removed = chargeCreated("50.00");
        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(STUB.baseUrl() + "/payments/"
                + removed.asaasPaymentId())).header("access_token", API_KEY).DELETE().build(),
                HttpResponse.BodyHandlers.discarding());

        assertThat(send(webhookEvent("evt_unpaid", "PAYMENT_CONFIRMED", unpaid.asaasPaymentId())).status()).isEqualTo(200);
        assertThat(send(webhookEvent("evt_value", "PAYMENT_RECEIVED", otherValue.asaasPaymentId())).status()).isEqualTo(200);
        assertThat(send(webhookEvent("evt_removed", "PAYMENT_CONFIRMED", removed.asaasPaymentId())).status()).isEqualTo(200);

        assertThat(result("evt_unpaid")).isEqualTo("NOT_CONFIRMED");
        assertThat(result("evt_value")).isEqualTo("NOT_CONFIRMED");
        assertThat(result("evt_removed")).isEqualTo("NOT_CONFIRMED");
        assertThat(jdbc.sql("SELECT count(*) FROM payment WHERE status = 'APPROVED'").query(Long.class).single()).isZero();
        assertThat(outboxEnvelopes("payment.approved.v1")).isEmpty();
        assertThat(output.getAll()).contains("webhook_not_confirmed").contains(unpaid.registrationId().toString());
    }

    @Test
    void aProviderFailureOrTimeoutIs502WithNothingSavedAndTheRedeliveryApproves() {
        var payment = chargeCreated("50.00");
        STUB.setCharge(payment.asaasPaymentId(), "CONFIRMED", new BigDecimal("50.00"));
        var body = webhookEvent("evt_retry", "PAYMENT_CONFIRMED", payment.asaasPaymentId());

        STUB.failNext("GET /v3/payments/", 500);
        assertThat(send(body).status()).isEqualTo(502);
        STUB.delayNext("GET /v3/payments/", Duration.ofSeconds(4));
        assertThat(send(body).status()).isEqualTo(502);
        assertThat(webhookEvents()).isZero();
        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("CHARGE_CREATED");

        assertThat(send(body).status()).isEqualTo(200);
        assertThat(result("evt_retry")).isEqualTo("APPROVED");
    }

    @Test
    void anUnreadableBodyIs400WithNothingSavedAndWithoutLoggingTheBody(CapturedOutput output) {
        var marker = "corpo-que-nao-pode-ir-ao-log";
        var bodies = new String[] {
                "{ " + marker,
                "{\"event\":\"PAYMENT_CONFIRMED\",\"payment\":{\"id\":\"pay_1\"},\"note\":\"" + marker + "\"}",
                "{\"id\":\"evt_no_type\",\"payment\":{\"id\":\"pay_1\"},\"note\":\"" + marker + "\"}",
                "{\"id\":\"evt_no_payment\",\"event\":\"PAYMENT_CONFIRMED\",\"note\":\"" + marker + "\"}",
                "{\"id\":\"" + "e".repeat(201) + "\",\"event\":\"PAYMENT_OVERDUE\"}",
                "{\"id\":\"evt_long_type\",\"event\":\"" + "E".repeat(101) + "\"}",
        };
        for (var body : bodies) {
            var res = send(body);
            assertThat(res.status()).as(body).isEqualTo(400);
            assertThat(res.json().path("type").asString()).endsWith("/validation");
        }
        assertThat(webhookEvents()).isZero();
        assertThat(output.getAll()).contains("webhook_malformed").doesNotContain(marker);
    }

    @Test
    void theBodyIsReadAsJsonWhateverTheContentTypeAndUnknownFieldsAreIgnored() {
        var res = call("POST", "/api/webhooks/asaas", null,
                "{\"id\":\"evt_text\",\"event\":\"PAYMENT_CREATED\",\"novidade\":{\"x\":1}}",
                "asaas-access-token", WEBHOOK_TOKEN, "Content-Type", "text/plain");

        assertThat(res.status()).isEqualTo(200);
        assertThat(result("evt_text")).isEqualTo("IGNORED");
    }

    @Test
    void aDeletedChargeEventHasNoEffectAndNeedsNoChargeId(CapturedOutput output) {
        var cancelled = chargeCreated("50.00");
        jdbc.sql("UPDATE payment SET status = 'CANCELLED' WHERE id = ?").param(cancelled.id()).update();
        var live = chargeCreated("50.00");

        assertThat(send(webhookEvent("evt_del_cancelled", "PAYMENT_DELETED", cancelled.asaasPaymentId())).status())
                .isEqualTo(200);
        assertThat(send(webhookEvent("evt_del_live", "PAYMENT_DELETED", live.asaasPaymentId())).status()).isEqualTo(200);
        assertThat(send("{\"id\":\"evt_del_noid\",\"event\":\"PAYMENT_DELETED\"}").status()).isEqualTo(200);

        assertThat(result("evt_del_cancelled")).isEqualTo("IGNORED");
        assertThat(result("evt_del_live")).isEqualTo("IGNORED");
        assertThat(result("evt_del_noid")).isEqualTo("IGNORED");
        assertThat(payment(live.registrationId()).orElseThrow().status()).isEqualTo("CHARGE_CREATED");
        assertThat(STUB.requests("GET /v3")).isZero();
        assertThat(output.getAll()).contains("charge_deleted_externally").contains(live.registrationId().toString());
    }

    @Test
    void aDatabaseFailureIs500SoTheProviderRedelivers() {
        var payment = chargeCreated("50.00");
        STUB.setCharge(payment.asaasPaymentId(), "CONFIRMED", new BigDecimal("50.00"));
        // falha de banco no meio do processamento: a tabela de deduplicação some durante a chamada
        jdbc.sql("ALTER TABLE webhook_event RENAME TO webhook_event_off").update();
        Response res;
        try {
            res = webhook(webhookEvent("evt_db_down", "PAYMENT_CONFIRMED", payment.asaasPaymentId()));
        } finally {
            jdbc.sql("ALTER TABLE webhook_event_off RENAME TO webhook_event").update();
        }

        assertThat(res.status()).isEqualTo(500);
        ContractValidators.assertValidResponse("POST", "/api/webhooks/asaas", res.status(), res.contentType(), res.body());
        assertThat(result("evt_db_down")).isNull();
        assertThat(webhook(webhookEvent("evt_db_down", "PAYMENT_CONFIRMED", payment.asaasPaymentId())).status())
                .isEqualTo(200);
        assertThat(result("evt_db_down")).isEqualTo("APPROVED");
    }
}
