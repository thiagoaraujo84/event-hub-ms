package eventhub.registrations.web;

import java.util.UUID;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

import eventhub.common.web.ProblemException;

/**
 * Identidade do chamador: o `sub` do JWT é o participante (nenhum cabeçalho é lido). Um `sub` ausente ou que não
 * seja UUID é 401, não erro inesperado.
 */
public record CurrentUser(UUID id) {

    public static CurrentUser from(Authentication authentication) {
        var jwt = (Jwt) authentication.getPrincipal();
        var subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) {
            throw ProblemException.unauthorized();
        }
        try {
            return new CurrentUser(UUID.fromString(subject));
        } catch (IllegalArgumentException e) {
            throw ProblemException.unauthorized();
        }
    }
}
