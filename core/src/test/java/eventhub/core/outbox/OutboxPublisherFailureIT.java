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

    @AfterEach
    void cleanup() {
        if (queue != null) {
            admin.deleteQueue(queue);
        }
    }

    private long pending() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single();
    }

    private void bind(Map<String, Object> args) {
        queue = "it." + UUID.randomUUID();
        var q = new Queue(queue, false, false, false, args);
        admin.declareQueue(q);
        admin.declareBinding(BindingBuilder.bind(q).to(new TopicExchange("core.events")).with("#"));
    }

    @Test
    void unroutableMessageStaysPendingUntilAQueueIsBound() {
        insertPendingOutbox(1, "activity.updated.v1");
        var before = pending();
        publisher.publishPending();
        assertThat(pending()).isEqualTo(before);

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
        var slow = new OutboxPublisher(jdbc, silent, json, tx, Duration.ofMillis(300));
        var before = pending();
        slow.publishPending();
        assertThat(pending()).isEqualTo(before);
    }
}
