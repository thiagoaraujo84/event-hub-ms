package eventhub.payments.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import eventhub.common.outbox.OutboxPublisher;
import eventhub.common.outbox.OutboxWriter;
import eventhub.payments.support.IntegrationTestBase;

/** T15 e T29 do lado de Pagamentos: `payment.approved.v1` gravado na outbox sobrevive ao broker fora e ao publicador parado. */
class OutboxResilienceIT extends IntegrationTestBase {

    @Autowired
    OutboxPublisher publisher;
    @Autowired
    OutboxWriter outbox;
    @Autowired
    TransactionTemplate tx;

    private final String queue = "it." + UUID.randomUUID();

    @BeforeEach
    void bind() {
        admin.declareQueue(new Queue(queue, false, false, false));
        admin.declareBinding(BindingBuilder.bind(new Queue(queue)).to(new TopicExchange("payments.events")).with("#"));
    }

    @AfterEach
    void unbind() {
        admin.deleteQueue(queue);
    }

    private long pending() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single();
    }

    private void writeApproved() {
        MDC.put("correlationId", UUID.randomUUID().toString());
        try {
            tx.executeWithoutResult(s -> outbox.write("payment.approved.v1", UUID.randomUUID().toString(), 3,
                    Map.of("registrationId", UUID.randomUUID().toString(), "paymentId", UUID.randomUUID().toString(),
                            "amount", "50.00")));
        } finally {
            MDC.remove("correlationId");
        }
    }

    @Test
    void anEventWrittenWhileTheBrokerIsDownIsDeliveredLater() {
        var docker = RABBIT.getDockerClient();
        docker.pauseContainerCmd(RABBIT.getContainerId()).exec();
        try {
            writeApproved();
            assertThat(pending()).isEqualTo(1);
        } finally {
            docker.unpauseContainerCmd(RABBIT.getContainerId()).exec();
        }
        Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            publisher.publishPending();
            assertThat(pending()).isZero();
        });
        assertThat(rabbit.receive(queue, 5000)).isNotNull();
    }

    @Test
    void stoppedPublisherLeavesTheEventPendingUntilItRuns() {
        writeApproved();
        // o agendamento está desligado nos testes (poll-interval=1h): nada saiu ainda
        assertThat(pending()).isEqualTo(1);

        publisher.publishPending();

        assertThat(pending()).isZero();
        assertThat(rabbit.receive(queue, 5000).getMessageProperties().getReceivedRoutingKey())
                .isEqualTo("payment.approved.v1");
    }

    @Test
    void concurrentPublishersDoNotDuplicateDelivery() throws Exception {
        insertPendingOutbox(30, "payment.approved.v1");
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
