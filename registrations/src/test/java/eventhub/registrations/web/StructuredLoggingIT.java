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

    @org.springframework.beans.factory.annotation.Autowired
    private eventhub.registrations.registration.ExpirationJob expirationJob;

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
    void theCancellationLeavesATraceableJsonLogAndTheSameCorrelationIdInTheEvent(CapturedOutput out) {
        var activity = replicateActivity(10, "0.00");
        var started = replicateActivity(10, "0.00");
        var token = token("participant");
        var key = "chave-secreta-" + UUID.randomUUID();
        var registrationId = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", key).json().get("id").asString();
        var late = call("POST", "/api/registrations", token, "{\"activityId\":\"" + started + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID()).json().get("id").asString();
        startActivityNow(started);
        var correlation = UUID.randomUUID().toString();

        var res = call("POST", "/api/registrations/" + registrationId + "/cancel", token, null,
                "X-Correlation-Id", correlation);
        var closed = call("POST", "/api/registrations/" + late + "/cancel", token, null, "X-Correlation-Id", correlation);

        assertThat(res.status()).isEqualTo(200);
        assertThat(closed.status()).isEqualTo(422);
        assertThat(res.header("X-Correlation-Id")).isEqualTo(correlation);
        var lines = jsonLines(out);
        assertThat(lines).anyMatch(l -> "INFO".equals(l.path("level").asString())
                && l.path("message").asString().contains("Inscrição cancelada")
                && correlation.equals(mdc(l, "correlationId")) && registrationId.equals(mdc(l, "registrationId")));
        assertThat(lines).anyMatch(l -> "WARN".equals(l.path("level").asString())
                && l.path("message").asString().contains("status=422")
                && l.path("message").asString().contains("rota=POST /api/registrations/" + late + "/cancel")
                && correlation.equals(mdc(l, "correlationId")));
        assertThat(outboxEnvelopes("registration.cancelled.v1")).singleElement()
                .satisfies(e -> assertThat(e.get("correlationId").asString()).isEqualTo(correlation));
        assertThat(out.getOut()).doesNotContain(token).doesNotContain("Bearer ").doesNotContain(key)
                .doesNotContain("@eventhub.local");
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

    /** T32 (US6): expiração pelo job e recusa trazem o correlationId do pedido original; a promovida, o da causa. */
    @Test
    void expiryAndRejectionLogTheOriginalCorrelationId(CapturedOutput out) {
        var activity = replicateActivity(1, "50.00", true);
        var correlation = UUID.randomUUID().toString();
        var holder = call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID(), "X-Correlation-Id", correlation).json().get("id").asString();
        var promoted = call("POST", "/api/registrations", eventhub.registrations.support.Participants.token(0),
                "{\"activityId\":\"" + activity + "\"}", "Idempotency-Key", "k-" + UUID.randomUUID())
                .json().get("id").asString();

        clock.set(java.time.Instant.now().plus(16, java.time.temporal.ChronoUnit.MINUTES));
        expirationJob.expireDue();

        var lines = jsonLines(out);
        assertThat(lines).anyMatch(l -> l.path("message").asString().contains("Inscrição expirada")
                && correlation.equals(mdc(l, "correlationId")) && holder.equals(mdc(l, "registrationId")));
        assertThat(outboxEnvelopes("registration.expired.v1").get(0).get("correlationId").asString())
                .isEqualTo(correlation);

        clock.set(java.time.Instant.now().plus(32, java.time.temporal.ChronoUnit.MINUTES));
        expirationJob.expireDue();
        assertThat(jsonLines(out)).as("a promovida expira com o correlationId da causa da promoção (a expiração)")
                .anyMatch(l -> l.path("message").asString().contains("Inscrição expirada")
                        && correlation.equals(mdc(l, "correlationId")) && promoted.equals(mdc(l, "registrationId")));

        var rejectedActivity = replicateActivity(1, "50.00");
        var rejected = call("POST", "/api/registrations", token("participant"),
                "{\"activityId\":\"" + rejectedActivity + "\"}", "Idempotency-Key", "k-" + UUID.randomUUID())
                .json().get("id").asString();
        var paymentCorrelation = UUID.randomUUID();
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("registrationId", rejected);
        payload.put("paymentId", UUID.randomUUID().toString());
        payload.put("reason", "REFUSED");
        publishEvent("payments.events", "payment.rejected.v1", payload.get("paymentId").toString(), 3, payload,
                paymentCorrelation);
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> jsonLines(out).stream()
                .anyMatch(l -> l.path("message").asString().contains("pagamento recusado")
                        && paymentCorrelation.toString().equals(mdc(l, "correlationId"))
                        && rejected.equals(mdc(l, "registrationId"))));
    }
}
