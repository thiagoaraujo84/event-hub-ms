package eventhub.core.organization;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrganizationRepository {

    public record Organization(UUID organizationId, String name) {
    }

    private final JdbcClient jdbc;

    OrganizationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Organization> findByMember(UUID userId) {
        return jdbc.sql("""
                SELECT o.id, o.name FROM organization o
                JOIN organization_member m ON m.organization_id = o.id
                WHERE m.user_id = :userId ORDER BY o.name
                """)
                .param("userId", userId)
                .query((rs, n) -> new Organization(rs.getObject("id", UUID.class), rs.getString("name")))
                .list();
    }

    public boolean exists(UUID organizationId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM organization WHERE id = :id)")
                .param("id", organizationId).query(Boolean.class).single();
    }

    public boolean isMember(UUID organizationId, UUID userId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM organization_member WHERE organization_id = :o AND user_id = :u)")
                .param("o", organizationId).param("u", userId).query(Boolean.class).single();
    }
}
