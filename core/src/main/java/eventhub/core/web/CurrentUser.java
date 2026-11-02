package eventhub.core.web;

import java.util.UUID;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

/** Identidade do chamador: `sub` do JWT e papéis de `realm_access.roles` (nenhum cabeçalho é lido). */
public record CurrentUser(UUID id, boolean organizer) {

    public static CurrentUser from(Authentication authentication) {
        var jwt = (Jwt) authentication.getPrincipal();
        var organizer = authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ORGANIZER"));
        return new CurrentUser(UUID.fromString(jwt.getSubject()), organizer);
    }
}
