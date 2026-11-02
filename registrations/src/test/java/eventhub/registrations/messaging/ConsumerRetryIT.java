package eventhub.registrations.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import eventhub.registrations.replica.ActivityReplica;
import eventhub.registrations.support.IntegrationTestBase;

@ExtendWith(OutputCaptureExtension.class)
class ConsumerRetryIT extends IntegrationTestBase {

    private static final String DLQ = "registrations.core.dlq";

    @MockitoSpyBean
    ActivityReplica replica;

    @AfterEach
    void drainDlq() {
        while (rabbit.receive(DLQ) != null) {
            // limpa para não vazar entre testes
        }
    }

    private void sendRaw(String type, byte[] body) {
        rabbit.send("core.events", type, MessageBuilder.withBody(body).setContentType("application/json")
                .setMessageId(UUID.randomUUID().toString()).build());
    }

    private Message awaitDlq() {
        var holder = new Message[1];
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> {
            holder[0] = rabbit.receive(DLQ);
            return holder[0] != null;
        });
        return holder[0];
    }

    @Test
    void topologyHasTheServiceQueueThreeRetryQueuesAndTheDlq() {
        rabbit.execute(channel -> {
            for (var q : List.of("registrations.core", "registrations.core.retry.1", "registrations.core.retry.2",
                    "registrations.core.retry.3", DLQ)) {
                channel.queueDeclarePassive(q);
            }
            return null;
        });
    }

    @Test
    void poisonMessageGoesThroughTheThreeRetriesAndEndsInTheDlq() {
        sendRaw("activity.updated.v1", "{ isto nao e json".getBytes());

        var dead = awaitDlq();
        assertThat(new String(dead.getBody())).isEqualTo("{ isto nao e json");
        // o RabbitMQ não preserva o x-death numa mensagem republicada pelo cliente; a contagem é o x-attempt
        assertThat((Number) dead.getMessageProperties().getHeader("x-attempt")).isEqualTo(3);
    }

    @Test
    void payloadsThatBreakTheReplicaRulesGoToTheDlqWithoutChangingTheReplica() {
        var zeroCapacity = UUID.randomUUID();
        var invertedWindow = UUID.randomUUID();
        publishCoreEvent("activity.published.v1", zeroCapacity.toString(), 1,
                activityPayload(zeroCapacity, 0, "0.00", hoursAgo(1), inDays(1)));
        var inverted = new LinkedHashMap<>(activityPayload(invertedWindow, 10, "0.00", hoursAgo(1), inDays(1)));
        inverted.put("registrationOpensAt", inDays(2).toString());
        publishCoreEvent("activity.published.v1", invertedWindow.toString(), 1, inverted);

        awaitDlq();
        awaitDlq();

        assertThat(jdbc.sql("SELECT count(*) FROM activity_capacity WHERE activity_id IN (?, ?)")
                .params(zeroCapacity, invertedWindow).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM processed_events").query(Long.class).single())
                .as("a falha desfaz o registro de deduplicação").isZero();
    }

    @Test
    void messageThatFailsOnceIsAppliedOnceAfterTheRetry(CapturedOutput output) {
        doThrow(new IllegalStateException("falha transitória")).doCallRealMethod().when(replica).apply(any(), anyLong());
        var id = UUID.randomUUID();
        var messageId = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        publishCoreEvent(messageId, "activity.published.v1", id.toString(), 1,
                activityPayload(id, 14, "0.00", hoursAgo(1), inDays(1)), correlation);

        awaitReplicaVersion(id, 1);

        assertThat(jdbc.sql("SELECT count(*) FROM processed_events WHERE message_id = ?").param(messageId)
                .query(Long.class).single()).isEqualTo(1L);
        assertThat(output.getAll()).contains(correlation.toString()).contains("activity.published.v1");
        assertThat(rabbit.receive(DLQ)).isNull();
    }
}
