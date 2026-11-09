package eventhub.core.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.UUID;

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
import eventhub.core.support.ContractValidators;

class OutboxEnvelopeContractIT extends EventFixtures {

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
    void everyPublishedMessageMatchesItsContractAndCarriesNoPersonalData() {
        markSeedPending();
        var event = createPublishedEvent("organizer", DEMO, "E");
        var a = createActivity("organizer", event, "A");
        call("POST", "/api/activities/" + a + "/publish", token("organizer"), null);
        call("PUT", "/api/activities/" + a, token("organizer"), activityJson("A", "25.50", 10));
        call("PUT", "/api/activities/" + a, token("organizer"), activityJson("A", "25.50", 11));

        publisher.publishPending();

        var versions = new ArrayList<Long>();
        var types = new ArrayList<String>();
        for (var m = rabbit.receive(queue, 3000); m != null; m = rabbit.receive(queue, 500)) {
            var body = new String(m.getBody());
            var envelope = JSON.readTree(body);
            ContractValidators.assertValidEvent(envelope.get("type").asString(), envelope);
            assertThat(body).doesNotContain("@eventhub.local").doesNotContain("cpf").doesNotContain("Paula");
            types.add(envelope.get("type").asString());
            if (envelope.get("type").asString().equals("activity.updated.v1")) {
                versions.add(envelope.get("aggregateVersion").asLong());
            }
        }
        assertThat(types).contains("organization.member-added.v1", "event.published.v1", "activity.published.v1",
                "activity.updated.v1");
        assertThat(versions).hasSize(2).isSorted();
        assertThat(versions.get(1)).isGreaterThan(versions.get(0));
    }
}
