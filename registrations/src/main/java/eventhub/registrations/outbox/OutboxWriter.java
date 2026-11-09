package eventhub.registrations.outbox;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Grava o evento de domínio na mesma transação do comando (ADR-006).
 * ponytail: cópia do Núcleo; extrair para um módulo `common/` quando Pagamentos (S4) precisar do mesmo código.
 */
@Component
public class OutboxWriter {

    private static final Logger log = LoggerFactory.getLogger(OutboxWriter.class);

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Clock clock;

    OutboxWriter(JdbcClient jdbc, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    public void write(String type, String aggregateId, long aggregateVersion, Map<String, Object> payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A outbox só pode ser gravada dentro da transação do comando");
        }
        var correlationId = MDC.get("correlationId");
        jdbc.sql("""
                INSERT INTO outbox (message_id, type, aggregate_id, aggregate_version, payload, correlation_id, occurred_at)
                VALUES (:messageId, :type, :aggregateId, :version, CAST(:payload AS jsonb), :correlationId, :occurredAt)
                """)
                .param("messageId", UUID.randomUUID())
                .param("type", type)
                .param("aggregateId", aggregateId)
                .param("version", aggregateVersion)
                .param("payload", json.writeValueAsString(payload))
                .param("correlationId", correlationId == null ? UUID.randomUUID() : UUID.fromString(correlationId))
                .param("occurredAt", java.sql.Timestamp.from(clock.instant()))
                .update();
        log.info("Evento registrado: type={} aggregateId={} aggregateVersion={}", type, aggregateId, aggregateVersion);
    }
}
