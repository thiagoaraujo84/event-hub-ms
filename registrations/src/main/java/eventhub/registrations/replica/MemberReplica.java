package eventhub.registrations.replica;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Réplica local do vínculo organizador↔organização (ADR-009). A remoção é um marcador com a versão, para um
 * `member-added` antigo reprocessado depois não ressuscitar o vínculo (ADR-008).
 */
@Component
public class MemberReplica {

    private final JdbcClient jdbc;

    MemberReplica(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return true se o evento foi aplicado; false se a versão era antiga ou repetida */
    @Transactional
    public boolean apply(UUID organizationId, UUID userId, boolean removed, long version) {
        return jdbc.sql("""
                INSERT INTO organization_member AS m (organization_id, user_id, version, removed)
                VALUES (:organizationId, :userId, :version, :removed)
                ON CONFLICT (organization_id, user_id) DO UPDATE SET version = EXCLUDED.version, removed = EXCLUDED.removed
                WHERE m.version < EXCLUDED.version
                """)
                .param("organizationId", organizationId)
                .param("userId", userId)
                .param("version", version)
                .param("removed", removed)
                .update() == 1;
    }
}
