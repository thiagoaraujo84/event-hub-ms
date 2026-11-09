package eventhub.registrations.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import eventhub.registrations.support.IntegrationTestBase;

@TestPropertySource(properties = "eventhub.outbox.poll-interval=200ms")
class OutboxSchedulerIT extends IntegrationTestBase {

    @Autowired
    AmqpAdmin admin;

    @Test
    void scheduledPublisherDrainsPendingRows() {
        var queue = "it." + UUID.randomUUID();
        admin.declareQueue(new Queue(queue, false, false, false));
        admin.declareBinding(BindingBuilder.bind(new Queue(queue)).to(new TopicExchange("registrations.events")).with("#"));
        try {
            insertPendingOutbox(2, "registration.created.v1");
            Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                    assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single()).isZero());
        } finally {
            admin.deleteQueue(queue);
        }
    }
}
