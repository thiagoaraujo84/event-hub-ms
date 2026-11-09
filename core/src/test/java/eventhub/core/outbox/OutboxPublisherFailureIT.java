package eventhub.core.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import eventhub.core.support.IntegrationTestBase;

class OutboxPublisherFailureIT extends IntegrationTestBase {

    @Autowired
    OutboxPublisher publisher;
    @Autowired
    AmqpAdmin admin;
    @Autowired
    RabbitTemplate rabbit;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    JsonMapper json;

    private String queue;
    private final java.util.List<String> extraQueues = new java.util.ArrayList<>();

    @AfterEach
    void cleanup() {
        if (queue != null) {
            admin.deleteQueue(queue);
        }
        extraQueues.forEach(admin::deleteQueue);
    }

    private long pending() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single();
    }

    /** Simula o fim do backoff das linhas devolvidas como não roteáveis. */
    private void backoffElapsed() {
        jdbc.sql("UPDATE outbox SET next_attempt_at = now() - interval '1 second' WHERE next_attempt_at IS NOT NULL")
                .update();
    }

    private void bind(Map<String, Object> args) {
        queue = "it." + UUID.randomUUID();
        var q = new Queue(queue, false, false, false, args);
        admin.declareQueue(q);
        admin.declareBinding(BindingBuilder.bind(q).to(new TopicExchange("core.events")).with("#"));
    }

    private String bindKey(String routingKey, Map<String, Object> args) {
        var name = "it." + UUID.randomUUID();
        var q = new Queue(name, false, false, false, args);
        admin.declareQueue(q);
        admin.declareBinding(BindingBuilder.bind(q).to(new TopicExchange("core.events")).with(routingKey));
        extraQueues.add(name);
        return name;
    }

    @Test
    void unroutableRowDoesNotBlockTheFollowingRows() {
        // só a chave activity.updated.v1 tem fila; event.published.v1 vem antes e não tem
        var routable = bindKey("activity.updated.v1", Map.of());
        insertPendingOutbox(1, "event.published.v1");
        insertPendingOutbox(1, "activity.updated.v1");

        publisher.publishPending();

        assertThat(pending()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT type FROM outbox WHERE published_at IS NULL").query(String.class).single())
                .isEqualTo("event.published.v1");
        assertThat(rabbit.receive(routable, 5000)).isNotNull();

        // a linha pendente só é tentada de novo depois do backoff
        publisher.publishPending();
        assertThat(pending()).isEqualTo(1);
        backoffElapsed();
        var late = bindKey("event.published.v1", Map.of());
        publisher.publishPending();
        assertThat(pending()).isZero();
        assertThat(rabbit.receive(late, 5000)).isNotNull();
    }

    @Test
    void unroutableRowsBeyondTheBatchSizeDoNotStarveALaterRoutableRow() {
        var routable = bindKey("activity.updated.v1", Map.of());
        insertPendingOutbox(101, "event.published.v1");
        insertPendingOutbox(1, "activity.updated.v1");

        // a primeira passada só vê as 100 primeiras; com o backoff elas saem da frente na segunda
        publisher.publishPending();
        publisher.publishPending();

        assertThat(rabbit.receive(routable, 5000)).isNotNull();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL AND type = 'activity.updated.v1'")
                .query(Long.class).single()).isZero();
        assertThat(pending()).isEqualTo(101);
    }

    @Test
    void unroutableRowWaitsForItsBackoffBeforeBeingTriedAgain() {
        insertPendingOutbox(1, "activity.updated.v1");
        publisher.publishPending();
        assertThat(jdbc.sql("SELECT next_attempt_at > now() FROM outbox WHERE type = 'activity.updated.v1'").query(Boolean.class).single()).isTrue();

        // a fila aparece, mas a linha ainda está no backoff
        bind(Map.of());
        publisher.publishPending();
        assertThat(pending()).isEqualTo(1);

        backoffElapsed();
        publisher.publishPending();
        assertThat(pending()).isZero();
        assertThat(rabbit.receive(queue, 5000)).isNotNull();
    }

    @Test
    void brokerNackStillInterruptsTheBatchAndKeepsOrder() {
        var full = bindKey("activity.updated.v1", Map.of("x-max-length", 1, "x-overflow", "reject-publish"));
        var other = bindKey("event.published.v1", Map.of());
        // enche a fila: a próxima publicação em activity.updated.v1 recebe nack
        rabbit.convertAndSend("core.events", "activity.updated.v1", "enche");
        insertPendingOutbox(1, "activity.updated.v1");
        insertPendingOutbox(1, "event.published.v1");

        publisher.publishPending();

        // o nack da primeira linha interrompe o lote: a segunda, roteável, também continua pendente
        assertThat(pending()).isEqualTo(2);
        assertThat(rabbit.receive(other, 500)).isNull();

        rabbit.receive(full, 5000);
        publisher.publishPending();
        assertThat(pending()).isZero();
    }

    @Test
    void unroutableMessageStaysPendingUntilAQueueIsBound() {
        insertPendingOutbox(1, "activity.updated.v1");
        var before = pending();
        publisher.publishPending();
        assertThat(pending()).isEqualTo(before);

        backoffElapsed();
        bind(Map.of());
        publisher.publishPending();
        assertThat(pending()).isZero();
    }

    @Test
    void brokerNackKeepsRowPending() {
        bind(Map.of("x-max-length", 1, "x-overflow", "reject-publish"));
        insertPendingOutbox(2, "activity.updated.v1");
        publisher.publishPending();
        // a fila aceita 1; a segunda recebe nack do broker
        assertThat(pending()).isEqualTo(1);

        rabbit.receive(queue, 5000);
        publisher.publishPending();
        assertThat(pending()).isZero();
    }

    @Test
    void confirmTimeoutKeepsRowPending() {
        var silent = new RabbitTemplate() {
            @Override
            public void send(String exchange, String routingKey, Message message, CorrelationData correlationData) {
                // o confirm nunca chega
            }
        };
        var slow = new OutboxPublisher(jdbc, silent, json, tx, Duration.ofMillis(300), Duration.ofSeconds(60));
        var before = pending();
        slow.publishPending();
        assertThat(pending()).isEqualTo(before);
    }
}
