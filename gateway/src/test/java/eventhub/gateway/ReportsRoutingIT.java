package eventhub.gateway;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReportsRoutingIT extends GatewayTestBase {

    @BeforeEach
    void resetReports() {
        REPORTS_PATH.set(null);
        REPORTS_HEADERS.set(null);
    }

    @Test
    void forwardsReportsWithTokenAndCorrelation() throws Exception {
        var bearer = token("eventhub", "organizer@eventhub.local", PASSWORD);
        var correlation = UUID.randomUUID().toString();
        var path = "/api/reports/events/" + UUID.randomUUID();
        var response = get(path + "?limit=1&offset=2", bearer, "X-Correlation-Id", correlation);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(REPORTS_PATH.get()).isEqualTo(path);
        assertThat(REPORTS_HEADERS.get().getFirst("Authorization")).isEqualTo("Bearer " + bearer);
        assertThat(REPORTS_HEADERS.get().getFirst("X-Correlation-Id")).isEqualTo(correlation);
    }

    @Test
    void rejectsMissingTokenBeforeCallingReports() throws Exception {
        assertThat(get("/api/reports/events/" + UUID.randomUUID(), null).statusCode()).isEqualTo(401);
        assertThat(REPORTS_PATH.get()).isNull();
    }

    @Test
    void internalHealthDoesNotRouteToReports() throws Exception {
        assertThat(get("/health", token("eventhub", "organizer@eventhub.local", PASSWORD)).statusCode()).isEqualTo(403);
        assertThat(REPORTS_PATH.get()).isNull();
    }
}
