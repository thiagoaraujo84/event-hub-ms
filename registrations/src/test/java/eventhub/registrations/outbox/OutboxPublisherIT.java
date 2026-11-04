package eventhub.registrations.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;

import eventhub.registrations.support.IntegrationTestBase;

class OutboxPublisherIT extends IntegrationTestBase {

    @Autowired
    OutboxPublisher publisher;
    @Autowired
    RabbitTemplate rabbit;
    @Autowired
    AmqpAdmin admin;

    private final String queue = "it." + UUID.randomUUID();

    @BeforeEach
    void bindQueue() {
        admin.declareQueue(new Queue(queue, false, false, false));
        admin.declareBinding(BindingBuilder.bind(new Queue(queue)).to(new TopicExchange("registrations.events")).with("#"));
    }

    @AfterEach
    void unbind() {
        admin.deleteQueue(queue);
    }

    @Test
    void pendingRowsAreDeliveredInOrderWithAmqpMetadataThenMarked() {
        insertPendingOutbox(3, "registration.confirmed.v1");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL AND type = 'registration.confirmed.v1'")
                .query(Long.class).single()).isEqualTo(3);
        publisher.publishPending();

        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single()).isZero();
        var ids = new ArrayList<String>();
        for (int i = 0; i < 3; i++) {
            var m = rabbit.receive(queue, 5000);
            assertThat(m).isNotNull();
            assertThat(m.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
            assertThat(m.getMessageProperties().getReceivedRoutingKey()).isEqualTo(JSON.readTree(new String(m.getBody())).get("type").asString());
            assertThat(m.getMessageProperties().getMessageId()).isEqualTo(JSON.readTree(new String(m.getBody())).get("messageId").asString());
            ids.add(m.getMessageProperties().getMessageId());
        }
        var order = jdbc.sql("SELECT message_id::text FROM outbox WHERE type = 'registration.confirmed.v1' ORDER BY id").query(String.class).list();
        assertThat(ids).containsExactlyElementsOf(order);
    }
}
