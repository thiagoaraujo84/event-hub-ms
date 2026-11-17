package eventhub.registrations.replica;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.IntegrationTestBase;

/** S5, data-model: a migração V5 indexa as inscrições pagas pendentes pelo prazo, para o job de expiração (R1). */
class ExpirationSchemaIT extends IntegrationTestBase {

    @Test
    void v5IsApplied() {
        assertThat(jdbc.sql("SELECT success FROM flyway_schema_history WHERE version = '5'")
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void pendingPaymentsAreIndexedByDeadline() {
        var definition = jdbc.sql("SELECT indexdef FROM pg_indexes WHERE indexname = 'registration_pending_expires_idx'")
                .query(String.class).single();
        assertThat(definition).contains("ON public.registration").contains("(expires_at)")
                .contains("WHERE ((status)::text = 'PENDING_PAYMENT'::text)");
    }
}
