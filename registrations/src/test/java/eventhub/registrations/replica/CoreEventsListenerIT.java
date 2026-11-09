package eventhub.registrations.replica;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;

import eventhub.registrations.support.IntegrationTestBase;

class CoreEventsListenerIT extends IntegrationTestBase {

    @Autowired
    RabbitListenerEndpointRegistry listeners;
    @Autowired
    AmqpAdmin admin;
    @Autowired
    CachingConnectionFactory connections;

    @AfterEach
    void restartListeners() {
        listeners.getListenerContainers().forEach(c -> {
            if (!c.isRunning()) {
                c.start();
            }
        });
    }

    private java.util.Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT * FROM activity_capacity WHERE activity_id = ?").param(id).query().singleRow();
    }

    @Test
    void publishedEventReachesTheReplicaThroughTheServiceQueue() {
        var id = replicateActivity(25, "0.00");
        assertThat(row(id).get("capacity")).isEqualTo(25);
        assertThat(row(id).get("reserved")).isEqualTo(0);
    }

    @Test
    void sameMessageIdDeliveredTwiceHasOneEffect() {
        var id = UUID.randomUUID();
        var messageId = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        publishCoreEvent(messageId, "activity.published.v1", id.toString(), 1,
                activityPayload(id, 10, "0.00", hoursAgo(1), inDays(1)), correlation);
        awaitReplicaVersion(id, 1);
        // mesma mensagem, versão maior e capacidade diferente: só a deduplicação por messageId a impede de valer
        publishCoreEvent(messageId, "activity.updated.v1", id.toString(), 2,
                activityPayload(id, 99, "0.00", hoursAgo(1), inDays(1)), correlation);
        // uma mensagem nova depois dela serve de marcador de que a repetida já foi consumida
        var marker = UUID.randomUUID();
        publishCoreEvent("activity.published.v1", marker.toString(), 1,
                activityPayload(marker, 5, "0.00", hoursAgo(1), inDays(1)));
        awaitReplicaVersion(marker, 1);

        assertThat(row(id).get("capacity")).isEqualTo(10);
        assertThat(row(id).get("version")).isEqualTo(1L);
        assertThat(jdbc.sql("SELECT count(*) FROM processed_events WHERE message_id = ?").param(messageId)
                .query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void unknownFieldsInTheEnvelopeAndInThePayloadAreIgnored() {
        var id = UUID.randomUUID();
        var payload = new LinkedHashMap<>(activityPayload(id, 12, "0.00", hoursAgo(1), inDays(1)));
        payload.put("campoNovo", "x");
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("messageId", UUID.randomUUID().toString());
        envelope.put("type", "activity.published.v1");
        envelope.put("occurredAt", java.time.Instant.now().toString());
        envelope.put("correlationId", UUID.randomUUID().toString());
        envelope.put("aggregateId", id.toString());
        envelope.put("aggregateVersion", 1);
        envelope.put("campoNovoNoEnvelope", 1);
        envelope.put("payload", payload);
        rabbit.send("core.events", "activity.published.v1", MessageBuilder
                .withBody(JSON.writeValueAsString(envelope).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .setContentType("application/json").build());
        awaitReplicaVersion(id, 1);
        assertThat(row(id).get("capacity")).isEqualTo(12);
    }

    @Test
    void messagesPublishedWhileTheServiceIsStoppedAreConsumedWhenItReturns() {
        listeners.getListenerContainers().forEach(c -> c.stop());
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        publishCoreEvent("activity.published.v1", a.toString(), 1, activityPayload(a, 7, "0.00", hoursAgo(1), inDays(1)));
        publishCoreEvent("activity.published.v1", b.toString(), 1, activityPayload(b, 8, "0.00", hoursAgo(1), inDays(1)));
        assertThat(jdbc.sql("SELECT count(*) FROM activity_capacity WHERE activity_id IN (?, ?)").params(a, b)
                .query(Long.class).single()).isZero();

        listeners.getListenerContainers().forEach(c -> c.start());
        awaitReplicaVersion(a, 1);
        awaitReplicaVersion(b, 1);
    }

    @Test
    void serviceDeclaresTheCoreEventsExchangeItselfWithTheNucleusArguments() {
        // o Núcleo pode subir depois: sem a exchange nem a fila, o serviço as recria ao reconectar
        listeners.getListenerContainers().forEach(c -> c.stop());
        admin.deleteQueue("registrations.core");
        admin.deleteExchange("core.events");
        connections.resetConnection();
        listeners.getListenerContainers().forEach(c -> c.start());

        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                rabbit.execute(channel -> {
                    // redeclarar com os argumentos do Núcleo (topic, durável, sem auto-delete) não pode falhar
                    channel.exchangeDeclare("core.events", "topic", true, false, null);
                    channel.queueDeclarePassive("registrations.core");
                    return null;
                }));
        var id = replicateActivity(9, "0.00");
        assertThat(row(id).get("capacity")).isEqualTo(9);
    }
}
