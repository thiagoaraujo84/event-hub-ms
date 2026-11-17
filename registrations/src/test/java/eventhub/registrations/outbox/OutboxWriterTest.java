package eventhub.registrations.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import eventhub.common.outbox.OutboxWriter;
import eventhub.registrations.support.IntegrationTestBase;

class OutboxWriterTest extends IntegrationTestBase {

    @Autowired
    OutboxWriter outbox;

    @Autowired
    TransactionTemplate tx;

    @Test
    void writesEnvelopeFieldsInsideTransaction() {
        var correlationId = UUID.randomUUID().toString();
        var aggregateId = UUID.randomUUID().toString();
        MDC.put("correlationId", correlationId);
        try {
            tx.executeWithoutResult(s -> outbox.write("registration.created.v1", aggregateId, 3L, Map.of("eventId", aggregateId)));
        } finally {
            MDC.remove("correlationId");
        }

        var row = jdbc.sql("SELECT * FROM outbox WHERE aggregate_id = ?").param(aggregateId).query().singleRow();
        assertThat(row.get("type")).isEqualTo("registration.created.v1");
        assertThat(row.get("aggregate_version")).isEqualTo(3L);
        assertThat(row.get("correlation_id").toString()).isEqualTo(correlationId);
        assertThat(row.get("message_id")).isNotNull();
        assertThat(row.get("occurred_at")).isNotNull();
        assertThat(row.get("published_at")).isNull();
        assertThat(row.get("payload").toString()).contains(aggregateId);
    }

    @Test
    void rollbackLeavesNoRow() {
        var aggregateId = UUID.randomUUID().toString();
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            outbox.write("registration.created.v1", aggregateId, 1L, Map.of("eventId", aggregateId));
            throw new IllegalStateException("falha do comando");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = ?").param(aggregateId)
                .query(Long.class).single()).isZero();
    }

    @Test
    void requiresActiveTransaction() {
        assertThatThrownBy(() -> outbox.write("registration.created.v1", "x", 1L, Map.of()))
                .isInstanceOf(IllegalStateException.class);
    }
}
