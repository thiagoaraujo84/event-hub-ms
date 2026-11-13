package eventhub.core.organization;

import java.util.UUID;

import org.springframework.stereotype.Component;

import eventhub.common.web.ProblemException;
import eventhub.core.web.CurrentUser;

/**
 * Autorização de domínio (research R4). Consulta o vínculo a cada requisição, sem cache.
 * Em escrita aplica, nesta ordem: visibilidade (rascunho ou cancelado sem vínculo → 404) e
 * depois papel ORGANIZER e vínculo (→ 403).
 */
@Component
public class OrganizationAccess {

    private final OrganizationRepository organizations;

    OrganizationAccess(OrganizationRepository organizations) {
        this.organizations = organizations;
    }

    /** Leitura: recurso não publicado só é visível a membro; senão 404, igual ao de id inexistente. */
    public void requireVisible(UUID organizationId, boolean published, CurrentUser user) {
        if (!published && !organizations.isMember(organizationId, user.id())) {
            throw ProblemException.notFound();
        }
    }

    /** Escrita sobre recurso existente (ou sobre o evento pai de uma atividade). */
    public void requireWritable(UUID organizationId, boolean published, CurrentUser user) {
        var member = organizations.isMember(organizationId, user.id());
        if (!published && !member) {
            throw ProblemException.notFound();
        }
        if (!user.organizer() || !member) {
            throw ProblemException.forbidden();
        }
    }

    public boolean isMember(UUID organizationId, CurrentUser user) {
        return organizations.isMember(organizationId, user.id());
    }
}
