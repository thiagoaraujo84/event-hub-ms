package eventhub.registrations.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class ProblemDetailHandlerTest {

    private final ProblemDetailHandler handler = new ProblemDetailHandler(JsonMapper.builder().build());

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateWithSubject(String subject) {
        var jwt = Jwt.withTokenValue("t").header("alg", "none").subject(subject).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
    }

    @Test
    void a401ThrownByTheApplicationIsLoggedAtWarnWithoutAMalformedSubject(CapturedOutput out) {
        authenticateWithSubject("nao-e-uuid");

        handler.problem(ProblemException.unauthorized(), new MockHttpServletRequest("GET", "/api/registrations"));

        assertThat(out.getAll()).contains("WARN").contains("status=401").contains("/api/registrations")
                .doesNotContain("nao-e-uuid");
    }

    @Test
    void aWarnKeepsTheSubjectWhenItIsAUuid(CapturedOutput out) {
        var sub = UUID.randomUUID().toString();
        authenticateWithSubject(sub);

        handler.problem(ProblemException.forbidden(), new MockHttpServletRequest("GET", "/api/registrations"));

        assertThat(out.getAll()).contains("sub=" + sub).contains("status=403");
    }
}
