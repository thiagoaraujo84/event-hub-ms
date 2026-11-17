package eventhub.registrations.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import eventhub.common.web.ProblemException;

class CurrentUserTest {

    private static JwtAuthenticationToken token(String subject) {
        var builder = Jwt.withTokenValue("t").header("alg", "none").claim("scope", "x");
        if (subject != null) {
            builder.subject(subject);
        }
        var jwt = builder.build();
        return new JwtAuthenticationToken(jwt, List.of());
    }

    @Test
    void validSubjectBecomesTheCurrentUser() {
        var sub = UUID.randomUUID();
        assertThat(CurrentUser.from(token(sub.toString())).id()).isEqualTo(sub);
    }

    @Test
    void absentEmptyOrMalformedSubjectIs401NotAnUnexpectedError() {
        for (var subject : new String[] {null, "", "   ", "abc", "1234"}) {
            assertThatThrownBy(() -> CurrentUser.from(token(subject)))
                    .as("sub=%s", subject)
                    .isInstanceOfSatisfying(ProblemException.class, e -> {
                        assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
                        assertThat(e.type()).isEqualTo("unauthorized");
                    });
        }
    }
}
