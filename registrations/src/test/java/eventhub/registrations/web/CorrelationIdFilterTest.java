package eventhub.registrations.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    private String run(String header, AtomicReference<String> mdcSeen, MockHttpServletResponse res) throws Exception {
        var req = new MockHttpServletRequest();
        if (header != null) {
            req.addHeader("X-Correlation-Id", header);
        }
        FilterChain chain = (r, s) -> mdcSeen.set(MDC.get("correlationId"));
        filter.doFilter(req, res, chain);
        return res.getHeader("X-Correlation-Id");
    }

    @Test
    void validUuidIsKept() throws Exception {
        var id = UUID.randomUUID().toString();
        var mdc = new AtomicReference<String>();
        assertThat(run(id, mdc, new MockHttpServletResponse())).isEqualTo(id);
        assertThat(mdc.get()).isEqualTo(id);
    }

    @Test
    void absentOrInvalidGeneratesNewUuid() throws Exception {
        for (String header : new String[] {null, "not-a-uuid", "", "1234"}) {
            var mdc = new AtomicReference<String>();
            var out = run(header, mdc, new MockHttpServletResponse());
            assertThat(UUID.fromString(out)).isNotNull();
            assertThat(mdc.get()).isEqualTo(out);
        }
    }

    @Test
    void mdcIsClearedAfterRequest() throws Exception {
        run(null, new AtomicReference<>(), new MockHttpServletResponse());
        assertThat(MDC.get("correlationId")).isNull();
    }
}
