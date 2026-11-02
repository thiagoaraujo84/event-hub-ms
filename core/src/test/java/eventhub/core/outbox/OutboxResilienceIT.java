package eventhub.core.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;

import eventhub.core.event.EventFixtures;

class OutboxResilienceIT extends EventFixtures {

    @Autowired
    OutboxPublisher publisher;
    @Autowired
    RabbitTemplate rabbit;
    @Autowired
    AmqpAdmin admin;

    private final String queue = "it." + UUID.randomUUID();

    @BeforeEach
    void bind() {
        admin.declareQueue(new Queue(queue, false, false, false));
        admin.declareBinding(BindingBuilder.bind(new Queue(queue)).to(new TopicExchange("core.events")).with("#"));
    }

    @AfterEach
    void unbind() {
        admin.deleteQueue(queue);
    }

    @Test
    void businessCommandSucceedsWhileBrokerIsDownAndRowIsDeliveredLater() {
        var docker = RABBIT.getDockerClient();
        docker.pauseContainerCmd(RABBIT.getContainerId()).exec();
        String id;
        try {
            id = createEvent("organizer", DEMO, "Sem broker");
            assertThat(call("POST", "/api/events/" + id + "/publish", token("organizer"), null).status()).isEqualTo(200);
            assertThat(outboxEnvelopes("event.published.v1")).hasSize(1);
        } finally {
            docker.unpauseContainerCmd(RABBIT.getContainerId()).exec();
        }
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(60)).untilAsserted(() -> {
            publisher.publishPending();
            assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single()).isZero();
        });
    }

    @Test
    void concurrentPublishersDoNotDuplicateDelivery() throws Exception {
        insertPendingOutbox(30, "activity.updated.v1");
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        var a = pool.submit(() -> {
            start.await();
            publisher.publishPending();
            return null;
        });
        var b = pool.submit(() -> {
            start.await();
            publisher.publishPending();
            return null;
        });
        start.countDown();
        a.get();
        b.get();
        pool.shutdown();
        publisher.publishPending();

        var seen = new HashSet<String>();
        int total = 0;
        for (var m = rabbit.receive(queue, 3000); m != null; m = rabbit.receive(queue, 500)) {
            total++;
            seen.add(m.getMessageProperties().getMessageId());
        }
        assertThat(total).isEqualTo(30);
        assertThat(seen).hasSize(30);
    }
}
