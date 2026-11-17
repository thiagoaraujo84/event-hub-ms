package eventhub.common.outbox;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publica a outbox na exchange de eventos do serviço, `eventhub.outbox.exchange` (ADR-006). Um único publicador por serviço; a linha só é marcada
 * com ack do broker e sem return. Uma linha devolvida como não roteável (nenhuma fila ligada à chave) fica
 * pendente, com ERROR, mas não trava as seguintes: é problema de configuração, não do broker. Ela sai da frente
 * do lote por `next_attempt_at` (backoff por linha), para que muitas linhas sem fila não escondam as novas. Nack,
 * timeout e exceção continuam interrompendo o lote. ponytail: backoff fixo, sem crescimento; exponencial se o ruído
 * de um ERROR por minuto por linha atrapalhar.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int BATCH = 100;

    private enum Result { PUBLISHED, UNROUTABLE, FAILED }

    private record Row(long id, UUID messageId, String type, String aggregateId, long aggregateVersion, String payload,
                       UUID correlationId, java.time.Instant occurredAt) {
    }

    private final JdbcClient jdbc;
    private final RabbitTemplate rabbit;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final Duration confirmTimeout;
    private final Duration unroutableBackoff;
    private final String exchange;

    @org.springframework.beans.factory.annotation.Autowired
    public OutboxPublisher(JdbcClient jdbc, RabbitTemplate rabbit, JsonMapper json, TransactionTemplate tx,
                    @Value("${eventhub.outbox.confirm-timeout:5s}") Duration confirmTimeout,
                    @Value("${eventhub.outbox.unroutable-backoff:60s}") Duration unroutableBackoff,
                    @Value("${eventhub.outbox.exchange}") String exchange) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.json = json;
        this.tx = tx;
        this.confirmTimeout = confirmTimeout;
        this.unroutableBackoff = unroutableBackoff;
        this.exchange = exchange;
    }

    @Scheduled(initialDelayString = "${eventhub.outbox.poll-interval:1s}", fixedDelayString = "${eventhub.outbox.poll-interval:1s}")
    public void publishPending() {
        tx.executeWithoutResult(status -> {
            var rows = jdbc.sql("""
                    SELECT id, message_id, type, aggregate_id, aggregate_version, payload::text AS payload,
                           correlation_id, occurred_at
                    FROM outbox WHERE published_at IS NULL AND (next_attempt_at IS NULL OR next_attempt_at <= now())
                    ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED
                    """)
                    .param("limit", BATCH)
                    .query((rs, n) -> new Row(rs.getLong("id"), rs.getObject("message_id", UUID.class), rs.getString("type"),
                            rs.getString("aggregate_id"), rs.getLong("aggregate_version"), rs.getString("payload"),
                            rs.getObject("correlation_id", UUID.class), rs.getObject("occurred_at", java.time.OffsetDateTime.class).toInstant()))
                    .list();
            for (var row : rows) {
                var result = publish(row);
                if (result == Result.FAILED) {
                    // nack, timeout ou exceção: as seguintes esperam o próximo ciclo, preservando a ordem
                    break;
                }
                if (result == Result.UNROUTABLE) {
                    // sai da frente do lote até o backoff passar, para não esconder as linhas novas
                    jdbc.sql("UPDATE outbox SET next_attempt_at = now() + make_interval(secs => :secs) WHERE id = :id")
                            .param("secs", unroutableBackoff.toSeconds()).param("id", row.id()).update();
                }
                if (result == Result.PUBLISHED) {
                    jdbc.sql("UPDATE outbox SET published_at = now() WHERE id = :id").param("id", row.id()).update();
                }
            }
        });
    }

    private Result publish(Row row) {
        MDC.put("correlationId", row.correlationId().toString());
        try {
            var envelope = new LinkedHashMap<String, Object>();
            envelope.put("messageId", row.messageId().toString());
            envelope.put("type", row.type());
            envelope.put("occurredAt", row.occurredAt().toString());
            envelope.put("correlationId", row.correlationId().toString());
            envelope.put("aggregateId", row.aggregateId());
            envelope.put("aggregateVersion", row.aggregateVersion());
            envelope.put("payload", json.readTree(row.payload()));
            Message message = MessageBuilder
                    .withBody(json.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8))
                    .setMessageId(row.messageId().toString())
                    .setContentType("application/json")
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                    .build();
            var correlation = new CorrelationData(row.messageId().toString());
            rabbit.send(exchange, row.type(), message, correlation);
            var confirm = correlation.getFuture().get(confirmTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!confirm.ack()) {
                log.error("Broker recusou (nack) o evento publicado: type={} messageId={}", row.type(), row.messageId());
                return Result.FAILED;
            }
            if (correlation.getReturned() != null) {
                log.error("Evento não roteável (sem fila ligada): type={} messageId={}", row.type(), row.messageId());
                return Result.UNROUTABLE;
            }
            log.info("Evento publicado: type={} messageId={} aggregateId={}", row.type(), row.messageId(), row.aggregateId());
            return Result.PUBLISHED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.FAILED;
        } catch (Exception e) {
            log.error("Falha ao publicar evento: type={} messageId={} ({})", row.type(), row.messageId(), e.toString());
            return Result.FAILED;
        } finally {
            MDC.remove("correlationId");
        }
    }
}
