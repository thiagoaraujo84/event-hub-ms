package eventhub.registrations.replica;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Deduplicação por `messageId` (ADR-008). O registro entra na transação do efeito, então uma falha o desfaz e
 * a nova tentativa reprocessa. ponytail: sem expiração, job de limpeza se a tabela crescer.
 */
@Repository
class ProcessedEvents {

    private final JdbcClient jdbc;

    ProcessedEvents(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false se a mensagem já tinha sido processada */
    boolean markProcessed(UUID messageId) {
        return jdbc.sql("INSERT INTO processed_events (message_id) VALUES (:id) ON CONFLICT DO NOTHING")
                .param("id", messageId).update() == 1;
    }
}
