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
}
