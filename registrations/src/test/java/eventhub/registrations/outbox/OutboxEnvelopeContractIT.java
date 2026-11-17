package eventhub.registrations.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import tools.jackson.databind.JsonNode;

import eventhub.common.outbox.OutboxPublisher;
import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;

/** FR-021, SC-007: o que sai no broker segue o envelope do ADR-008, o schema do repositório e só tem identificadores. */
class OutboxEnvelopeContractIT extends IntegrationTestBase {

    @Autowired
    OutboxPublisher publisher;

    @Autowired
    eventhub.registrations.registration.ExpirationJob expirationJob;

    private final String queue = "it." + UUID.randomUUID();

    @BeforeEach
    void bind() {
        admin.declareQueue(new Queue(queue, false, false, false));
        admin.declareBinding(BindingBuilder.bind(new Queue(queue)).to(new TopicExchange("registrations.events")).with("#"));
    }

    @AfterEach
    void unbind() {
        admin.deleteQueue(queue);
    }

    private static Set<String> keys(JsonNode node) {
        var keys = new HashSet<String>();
        node.propertyNames().forEach(keys::add);
        return keys;
    }

    private JsonNode receiveAndCheck(String type) {
        var message = rabbit.receive(queue, 5000);
        assertThat(message).as(type).isNotNull();
        var envelope = JSON.readTree(new String(message.getBody()));
        assertThat(envelope.get("type").asString()).isEqualTo(type);
        assertThat(message.getMessageProperties().getReceivedRoutingKey()).isEqualTo(type);
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(envelope.get("messageId").asString());
        assertThat(message.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(keys(envelope)).containsExactlyInAnyOrder("messageId", "type", "occurredAt", "correlationId",
                "aggregateId", "aggregateVersion", "payload");
        ContractValidators.assertValidEvent(type, envelope);
        return envelope;
    }

    @Test
    void registrationEventsHaveTheEnvelopeTheSchemaAndOnlyIdentifiers() {
        var activity = replicateActivity(10, "0.00");
        call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-contract");

        publisher.publishPending();

        var created = receiveAndCheck("registration.created.v1");
        var confirmed = receiveAndCheck("registration.confirmed.v1");
        assertThat(keys(created.get("payload")))
                .containsExactlyInAnyOrder("registrationId", "activityId", "participantId", "status");
        assertThat(keys(confirmed.get("payload")))
                .containsExactlyInAnyOrder("registrationId", "activityId", "participantId");
        assertThat(created.get("aggregateVersion").asLong()).isEqualTo(1L);
        assertThat(confirmed.get("aggregateVersion").asLong()).isEqualTo(2L);
        assertThat(created.get("aggregateId").asString()).isEqualTo(confirmed.get("aggregateId").asString());
    }

    @Test
    void theCancellationEventHasTheEnvelopeTheSchemaAndOnlyIdentifiers() {
        var activity = replicateActivity(10, "0.00");
        var id = call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-contract").json().get("id").asString();
        call("POST", "/api/registrations/" + id + "/cancel", token("participant"), null);

        publisher.publishPending();

        receiveAndCheck("registration.created.v1");
        receiveAndCheck("registration.confirmed.v1");
        var cancelled = receiveAndCheck("registration.cancelled.v1");
        assertThat(keys(cancelled.get("payload")))
                .containsExactlyInAnyOrder("registrationId", "activityId", "participantId", "reason");
        assertThat(cancelled.get("aggregateId").asString()).isEqualTo(id);
        assertThat(cancelled.get("aggregateVersion").asLong()).isEqualTo(3L);
    }

    @Test
    void theExpiryEventHasTheEnvelopeTheSchemaAndOnlyIdentifiers() {
        var activity = replicateActivity(10, "50.00");
        var id = call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-contract").json().get("id").asString();
        clock.set(java.time.Instant.now().plus(16, java.time.temporal.ChronoUnit.MINUTES));
        expirationJob.expireDue();

        publisher.publishPending();

        receiveAndCheck("registration.created.v1");
        receiveAndCheck("payment.requested.v1");
        var expired = receiveAndCheck("registration.expired.v1");
        assertThat(keys(expired.get("payload"))).containsExactlyInAnyOrder("registrationId", "activityId", "participantId");
        assertThat(expired.get("aggregateId").asString()).isEqualTo(id);
        assertThat(expired.get("aggregateVersion").asLong()).isEqualTo(2L);
    }

    @Test
    void capacityConflictHasTheEnvelopeTheSchemaAndOnlyIdentifiersAndCounts() {
        var activity = replicateActivity(10, "0.00");
        jdbc.sql("UPDATE activity_capacity SET reserved = 4 WHERE activity_id = ?").param(activity).update();
        publishActivity("activity.updated.v1", activity, 2, "0.00", hoursAgo(1), inDays(1), 2);

        publisher.publishPending();

        var conflict = receiveAndCheck("activity.capacity-conflict.v1");
        assertThat(keys(conflict.get("payload")))
                .containsExactlyInAnyOrder("activityId", "requestedCapacity", "appliedCapacity", "reserved");
        assertThat(conflict.get("aggregateId").asString()).isEqualTo(activity.toString());
        assertThat(conflict.get("aggregateVersion").asLong()).isEqualTo(2L);
    }
}
