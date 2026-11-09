package eventhub.registrations.web;

import java.util.UUID;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Identidade do chamador: o `sub` do JWT é o participante (nenhum cabeçalho é lido). Um `sub` ausente ou que não
 * seja UUID é 401, não erro inesperado.
 * ponytail: derivada da cópia do Núcleo; extrair para um módulo `common/` quando Pagamentos (S4) precisar do mesmo código.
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
