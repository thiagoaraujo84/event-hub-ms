package eventhub.core.organization;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import eventhub.core.support.ContractValidators;
import eventhub.core.support.IntegrationTestBase;

class SeedIT extends IntegrationTestBase {

    private static final String ORGANIZER = "00000000-0000-4000-8000-000000000002";
    private static final String ORGANIZER2 = "00000000-0000-4000-8000-000000000004";
    private static final String DEMO = "10000000-0000-4000-8000-000000000001";
    private static final String OTHER = "10000000-0000-4000-8000-000000000002";

    @Autowired
    Flyway flyway;

    @Test
    void seedsOrganizationsAndMembers() {
        assertThat(jdbc.sql("SELECT id::text FROM organization ORDER BY id").query(String.class).list())
                .containsExactly(DEMO, OTHER);
        assertThat(jdbc.sql("SELECT organization_id::text || ':' || user_id::text FROM organization_member ORDER BY 1")
                .query(String.class).list())
                .containsExactly(DEMO + ":" + ORGANIZER, OTHER + ":" + ORGANIZER2);
    }

    @Test
    void emitsOneMemberAddedPerMemberWithValidContractAndNoPersonalData() {
        var envelopes = outboxEnvelopes("organization.member-added.v1");

        assertThat(envelopes).hasSize(2);
        for (var e : envelopes) {
            ContractValidators.assertValidEvent("organization.member-added.v1", e);
            assertThat(e.get("aggregateVersion").asInt()).isEqualTo(1);
            assertThat(e.get("aggregateId").asString())
                    .isEqualTo(e.get("payload").get("organizationId").asString() + ":" + e.get("payload").get("userId").asString());
            assertThat(e.get("payload").propertyNames()).containsExactlyInAnyOrder("organizationId", "userId");
        }
    }

    @Test
    void migratingAgainDuplicatesNothing() {
        flyway.migrate();

        assertThat(jdbc.sql("SELECT count(*) FROM organization").query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM organization_member").query(Long.class).single()).isEqualTo(2);
        assertThat(outboxEnvelopes("organization.member-added.v1")).hasSize(2);
    }
}
