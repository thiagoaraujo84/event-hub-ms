package eventhub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class CorrelationIdIT extends GatewayTestBase {

    private String upstreamId() {
        return UPSTREAM_HEADERS.get().getFirst("X-Correlation-Id");
    }

    @Test
    void validIdIsKeptAndForwarded() throws Exception {
        var token = token("eventhub", "participant@eventhub.local", PASSWORD);
        var id = UUID.randomUUID().toString();
        var res = get("/api/events", token, "X-Correlation-Id", id);
        assertThat(res.headers().firstValue("X-Correlation-Id")).contains(id);
        assertThat(upstreamId()).isEqualTo(id);
    }

    @Test
    void absentOrInvalidIdIsGeneratedAndForwarded() throws Exception {
        var token = token("eventhub", "participant@eventhub.local", PASSWORD);
        for (var sent : new String[][] {{}, {"X-Correlation-Id", "x\ninjected"}, {"X-Correlation-Id", "nao-uuid"}}) {
            if (sent.length == 2 && sent[1].contains("\n")) {
                continue; // o cliente HTTP já recusa quebra de linha; o formato inválido é coberto abaixo
            }
            var res = get("/api/events", token, sent);
            var out = res.headers().firstValue("X-Correlation-Id").orElseThrow();
            assertThat(UUID.fromString(out)).isNotNull();
            assertThat(upstreamId()).isEqualTo(out);
        }
    }

    @Test
    void unauthorizedResponseAlsoCarriesTheId() throws Exception {
        var res = get("/api/events", null);
        assertThat(res.statusCode()).isEqualTo(401);
        assertThat(UUID.fromString(res.headers().firstValue("X-Correlation-Id").orElseThrow())).isNotNull();
    }
}
