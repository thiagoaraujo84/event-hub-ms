package eventhub.registrations.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.registrations.support.IntegrationTestBase;
import tools.jackson.databind.JsonNode;

/** RQ06, FR-016a, FR-024: logs em JSON com correlationId e registrationId, sem token, chave, corpo nem dado pessoal. */
@ExtendWith(OutputCaptureExtension.class)
class StructuredLoggingIT extends IntegrationTestBase {

    private static java.util.List<JsonNode> jsonLines(CapturedOutput out) {
        return out.getOut().lines().filter(l -> l.startsWith("{")).map(JSON::readTree).toList();
    }

    private static String mdc(JsonNode line, String key) {
        var nested = line.path("mdc").path(key).asString();
        return nested.isEmpty() ? line.path(key).asString() : nested;
    }

    @Test
    void theRegistrationLeavesATraceableJsonLogWithoutSecrets(CapturedOutput out) {
        var activity = replicateActivity(10, "0.00");
        var other = replicateActivity(10, "0.00");
        var correlation = UUID.randomUUID().toString();
        var token = token("participant");
        var key = "chave-secreta-" + UUID.randomUUID();

        var created = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", key, "X-Correlation-Id", correlation);
        var registrationId = created.json().get("id").asString();
        call("GET", "/api/registrations", null, null);
        call("POST", "/api/registrations", token("organizer"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-403", "X-Correlation-Id", correlation);
        call("POST", "/api/registrations", token, "{\"activityId\":\"" + other + "\"}", "Idempotency-Key", key,
                "X-Correlation-Id", correlation);

        var lines = jsonLines(out);
        assertThat(lines).isNotEmpty().allSatisfy(l -> assertThat(l.has("service")).isTrue());
        assertThat(lines).anyMatch(l -> correlation.equals(mdc(l, "correlationId"))
                && registrationId.equals(mdc(l, "registrationId")));
        assertThat(lines).anyMatch(l -> l.path("message").asString().contains("Evento registrado")
                && correlation.equals(mdc(l, "correlationId")));
        for (var status : new String[] {"status=401", "status=403", "status=422"}) {
            assertThat(lines).as(status).anyMatch(l -> "WARN".equals(l.path("level").asString())
                    && l.path("message").asString().contains(status)
                    && l.path("message").asString().contains("rota=")
                    && l.path("message").asString().contains("sub="));
        }
        var text = out.getOut();
        assertThat(text).doesNotContain("@eventhub.local").doesNotContain("52998224725")
                .doesNotContain(token).doesNotContain("Bearer ").doesNotContain(key);
    }

    @Test
    void aConsumptionFailureLogsOnlyMessageIdTypeAndTheExceptionNeverThePayload(CapturedOutput out) {
        var secret = "valor-sensivel-" + UUID.randomUUID();
        var messageId = UUID.randomUUID().toString();
        rabbit.send("core.events", "activity.updated.v1", org.springframework.amqp.core.MessageBuilder
                .withBody(("{\"segredo\":\"" + secret + "\"}").getBytes()).setContentType("application/json")
                .setMessageId(messageId).build());

        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(20))
                .until(() -> out.getAll().contains("Tentativas esgotadas"));

        var text = out.getAll();
        assertThat(text).contains("type=activity.updated.v1").contains("messageId=" + messageId)
                .contains("causa=").doesNotContain(secret);
        while (rabbit.receive("registrations.core.dlq") != null) {
            // não deixa a mensagem venenosa na DLQ
        }
    }
}
