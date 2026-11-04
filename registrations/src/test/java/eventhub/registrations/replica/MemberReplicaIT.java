package eventhub.registrations.replica;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import tools.jackson.databind.json.JsonMapper;

class MemberReplicaIT extends IntegrationTestBase {

    @Autowired
    MemberReplica members;

    private final UUID org = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();

    private java.util.Map<String, Object> row() {
        return jdbc.sql("SELECT * FROM organization_member WHERE organization_id = ? AND user_id = ?")
                .params(org, user).query().singleRow();
    }

    @Test
    void addedCreatesTheMembershipAndRemovedMarksIt() {
        assertThat(members.apply(org, user, false, 1)).isTrue();
        assertThat(row().get("removed")).isEqualTo(false);
        assertThat(members.apply(org, user, true, 2)).isTrue();
        assertThat(row().get("removed")).isEqualTo(true);
        assertThat(row().get("version")).isEqualTo(2L);
    }

    @Test
    void removedConsumedBeforeAddedLeavesTheMembershipRemoved() {
        assertThat(members.apply(org, user, true, 2)).isTrue();
        assertThat(members.apply(org, user, false, 1)).isFalse();
        assertThat(row().get("removed")).isEqualTo(true);
        assertThat(row().get("version")).isEqualTo(2L);
    }

    @Test
    void repeatedEventHasNoEffect() {
        assertThat(members.apply(org, user, false, 1)).isTrue();
        assertThat(members.apply(org, user, false, 1)).isFalse();
        assertThat(jdbc.sql("SELECT count(*) FROM organization_member").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void theInjectedRemovedEventMatchesItsContract() {
        var envelope = JSON.readTree("""
                {"messageId":"%s","type":"organization.member-removed.v1","occurredAt":"2026-11-02T12:00:00Z",
                 "correlationId":"%s","aggregateId":"%s:%s","aggregateVersion":2,
                 "payload":{"organizationId":"%s","userId":"%s"}}
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), org, user, org, user));
        ContractValidators.assertValidEvent("organization.member-removed.v1", envelope);
    }
}
