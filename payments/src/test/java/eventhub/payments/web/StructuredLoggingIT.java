package eventhub.payments.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

import eventhub.payments.support.IntegrationTestBase;

/** RQ06, FR-031: logs JSON de Pagamentos com `service`, `correlationId` e `registrationId` no consumo e no webhook. */
@ExtendWith(OutputCaptureExtension.class)
class StructuredLoggingIT extends IntegrationTestBase {

    private static List<JsonNode> jsonLines(CapturedOutput out) {
        return out.getOut().lines().filter(l -> l.startsWith("{")).map(JSON::readTree).toList();
    }

    private static String mdc(JsonNode line, String key) {
        var nested = line.path("mdc").path(key).asString();
        return nested.isEmpty() ? line.path(key).asString() : nested;
    }

    @Test
    void theChargeTheWebhookAndTheCancellationLeaveTraceableJsonLines(CapturedOutput out) throws Exception {
        var registration = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), correlation);
        var created = awaitPaymentStatus(registration, "CHARGE_CREATED");
        STUB.pay(created.asaasPaymentId());
        var other = UUID.randomUUID();
        requestPayment(other, "50.00", inMinutes(15), UUID.randomUUID());
        awaitPaymentStatus(other, "CHARGE_CREATED");
        cancelRegistration(other, PARTICIPANT, UUID.randomUUID());
        awaitPaymentStatus(other, "CANCELLED");

        var lines = jsonLines(out);
        assertThat(lines).isNotEmpty().allSatisfy(l -> assertThat(l.path("service").asString()).isEqualTo("payments"));
        for (var message : new String[] {"Cobrança criada", "Pagamento aprovado"}) {
            assertThat(lines).as(message).anyMatch(l -> l.path("message").asString().contains(message)
                    && correlation.toString().equals(mdc(l, "correlationId"))
                    && registration.toString().equals(mdc(l, "registrationId")));
        }
        assertThat(lines).anyMatch(l -> l.path("message").asString().contains("Pagamento cancelado")
                && other.toString().equals(mdc(l, "registrationId")));
        assertThat(out.getOut()).doesNotContain(created.invoiceUrl()).doesNotContain(WEBHOOK_TOKEN).doesNotContain(API_KEY);
    }

    /** T32 (US6): recusa pelo webhook, cancelamento pela expiração e FAILED levam o correlationId do pedido original. */
    @Test
    void rejectionExpiryAndFailureCarryTheOriginalCorrelationId(CapturedOutput out) throws Exception {
        var refused = UUID.randomUUID();
        var refusedCorrelation = UUID.randomUUID();
        requestPayment(refused, "50.00", inMinutes(15), refusedCorrelation);
        var created = awaitPaymentStatus(refused, "CHARGE_CREATED");
        STUB.deliverEvent(created.asaasPaymentId(), "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED");
        awaitPaymentStatus(refused, "REJECTED");

        var expired = UUID.randomUUID();
        var expiredCorrelation = UUID.randomUUID();
        requestPayment(expired, "50.00", inMinutes(15), UUID.randomUUID());
        awaitPaymentStatus(expired, "CHARGE_CREATED");
        expireRegistration(expired, PARTICIPANT, expiredCorrelation);
        awaitPaymentStatus(expired, "CANCELLED");

        var failed = UUID.randomUUID();
        var failedCorrelation = UUID.randomUUID();
        for (int i = 0; i < 4; i++) {
            STUB.failNext("GET /v3/customers", 500);
        }
        jdbc.sql("DELETE FROM asaas_customer").update();
        requestPayment(failed, "50.00", inMinutes(15), failedCorrelation);
        awaitPaymentStatus(failed, "FAILED");

        var lines = jsonLines(out);
        assertThat(lines).anyMatch(l -> l.path("message").asString().contains("Pagamento sem aprovação")
                && refusedCorrelation.toString().equals(mdc(l, "correlationId"))
                && refused.toString().equals(mdc(l, "registrationId")));
        assertThat(outboxEnvelopes("payment.rejected.v1").stream()
                .filter(e -> e.get("payload").get("registrationId").asString().equals(refused.toString()))
                .map(e -> e.get("correlationId").asString())).containsExactly(refusedCorrelation.toString());
        assertThat(lines).anyMatch(l -> l.path("message").asString().contains("Pagamento cancelado")
                && expiredCorrelation.toString().equals(mdc(l, "correlationId"))
                && expired.toString().equals(mdc(l, "registrationId")));
        assertThat(lines).anyMatch(l -> l.path("message").asString().contains("Pagamento falhou")
                && failedCorrelation.toString().equals(mdc(l, "correlationId"))
                && failed.toString().equals(mdc(l, "registrationId")));
        assertThat(outboxEnvelopes("payment.rejected.v1").stream()
                .filter(e -> e.get("payload").get("registrationId").asString().equals(failed.toString()))
                .map(e -> e.get("correlationId").asString())).containsExactly(failedCorrelation.toString());
    }
}
