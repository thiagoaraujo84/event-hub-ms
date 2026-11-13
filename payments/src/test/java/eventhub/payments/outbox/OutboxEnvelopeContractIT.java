package eventhub.payments.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import eventhub.common.outbox.OutboxPublisher;
import eventhub.common.outbox.OutboxWriter;
import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/** FR-027: o que Pagamentos publica segue o envelope do ADR-008, o schema do repositório e só tem identificadores. */
class OutboxEnvelopeContractIT extends IntegrationTestBase {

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

    private static Set<String> keys(JsonNode node) {
        var keys = new HashSet<String>();
        node.propertyNames().forEach(keys::add);
        return keys;
    }

    @Test
    void paymentApprovedHasTheEnvelopeTheSchemaAndOnlyIdentifiers() {
        var paymentId = UUID.randomUUID();
        var correlationId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", UUID.randomUUID().toString());
        payload.put("paymentId", paymentId.toString());
        payload.put("amount", "50.00");
        MDC.put("correlationId", correlationId.toString());
        try {
            tx.executeWithoutResult(s -> outbox.write("payment.approved.v1", paymentId.toString(), 3, payload));
        } finally {
            MDC.remove("correlationId");
        }

        publisher.publishPending();

        var message = rabbit.receive(queue, 5000);
        assertThat(message).isNotNull();
        var envelope = JSON.readTree(new String(message.getBody()));
        assertThat(message.getMessageProperties().getReceivedRoutingKey()).isEqualTo("payment.approved.v1");
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(envelope.get("messageId").asString());
        assertThat(message.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(keys(envelope)).containsExactlyInAnyOrder("messageId", "type", "occurredAt", "correlationId",
                "aggregateId", "aggregateVersion", "payload");
        assertThat(keys(envelope.get("payload"))).containsExactlyInAnyOrder("registrationId", "paymentId", "amount");
        assertThat(envelope.get("correlationId").asString()).isEqualTo(correlationId.toString());
        ContractValidators.assertValidEvent("payment.approved.v1", envelope);
    }

    @Test
    void paymentRejectedHasTheEnvelopeTheSchemaAndOnlyIdentifiers() {
        var payment = chargeCreated("50.00");
        webhook(webhookEvent("evt_contract", "PAYMENT_OVERDUE", payment.asaasPaymentId()));

        publisher.publishPending();

        var message = rabbit.receive(queue, 5000);
        assertThat(message).isNotNull();
        var envelope = JSON.readTree(new String(message.getBody()));
        assertThat(message.getMessageProperties().getReceivedRoutingKey()).isEqualTo("payment.rejected.v1");
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(envelope.get("messageId").asString());
        assertThat(message.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(keys(envelope)).containsExactlyInAnyOrder("messageId", "type", "occurredAt", "correlationId",
                "aggregateId", "aggregateVersion", "payload");
        assertThat(keys(envelope.get("payload"))).containsExactlyInAnyOrder("registrationId", "paymentId", "reason");
        assertThat(envelope.get("aggregateId").asString()).isEqualTo(payment.id().toString());
        assertThat(envelope.get("correlationId").asString()).isEqualTo(payment.correlationId().toString());
        ContractValidators.assertValidEvent("payment.rejected.v1", envelope);
    }
}
