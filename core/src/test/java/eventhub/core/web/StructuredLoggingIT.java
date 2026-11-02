package eventhub.core.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.core.event.EventFixtures;

@ExtendWith(OutputCaptureExtension.class)
class StructuredLoggingIT extends EventFixtures {

    private static java.util.List<tools.jackson.databind.JsonNode> jsonLines(CapturedOutput out) {
        return out.getOut().lines().filter(l -> l.startsWith("{")).map(JSON::readTree).toList();
    }

    @Test
    void logsAreJsonWithCorrelationIdAndNoPersonalDataOrSecrets(CapturedOutput out) {
        var correlation = UUID.randomUUID().toString();
        var token = token("organizer");
        var key = "chave-secreta-" + UUID.randomUUID();
        call("POST", "/api/organizations/" + DEMO + "/events", token, eventJson("Evento logado"),
                "X-Correlation-Id", correlation, "Idempotency-Key", key);
        var id = call("GET", "/api/organizations/" + DEMO + "/events", token, null).json().get(0).get("eventId").asString();
        call("POST", "/api/events/" + id + "/publish", token, null, "X-Correlation-Id", correlation);
        call("GET", "/api/events", null, null);
        call("POST", "/api/organizations/" + DEMO + "/events", token("participant"), eventJson("x"), "X-Correlation-Id", correlation);
        call("POST", "/api/organizations/" + DEMO + "/events", token, eventJson("outro"), "Idempotency-Key", key,
                "X-Correlation-Id", correlation);

        var lines = jsonLines(out);
        assertThat(lines).isNotEmpty().allSatisfy(l -> assertThat(l.has("service")).isTrue());
        var text = out.getOut();
        assertThat(text).doesNotContain("@eventhub.local").doesNotContain("52998224725").doesNotContain("11144477735")
                .doesNotContain("Paula").doesNotContain("Otávio").doesNotContain("Evento logado")
                .doesNotContain(token).doesNotContain("Bearer ").doesNotContain(key);

        assertThat(lines).anyMatch(l -> l.path("message").asString().contains("Evento registrado")
                || l.path("message").asString().contains("Evento publicado"));
        for (var status : new String[] {"status=401", "status=403", "status=422"}) {
            assertThat(lines).as(status).anyMatch(l -> "WARN".equals(l.path("level").asString())
                    && l.path("message").asString().contains(status)
                    && l.path("message").asString().contains("rota=")
                    && l.path("message").asString().contains("sub="));
        }
        assertThat(lines).anyMatch(l -> correlation.equals(l.path("mdc").path("correlationId").asString())
                || correlation.equals(l.path("correlationId").asString()));
    }

    @Test
    void unexpectedErrorDoesNotLeakStackOrSql() {
        var res = call("POST", "/api/organizations/" + DEMO + "/events", token("organizer"),
                "{\"title\":\"t\",\"description\":\"d\",\"startsAt\":\"+300000-01-01T00:00:00Z\",\"endsAt\":\"+300001-01-01T00:00:00Z\"}");
        assertThat(res.status()).as(res.body()).isEqualTo(500);
        assertThat(res.body()).doesNotContain("SQL").doesNotContain("org.springframework").doesNotContain("at eventhub")
                .doesNotContain("event (").doesNotContain("Exception");
        if (res.status() == 500) {
            assertThat(res.json().get("type").asString()).endsWith("/problems/internal-error");
        }
    }
}
