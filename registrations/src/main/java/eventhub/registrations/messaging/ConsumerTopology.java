package eventhub.registrations.messaging;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topologia de consumo de Inscrições (ADR-003): a fila `registrations.core` ligada à `core.events`, três filas de
 * retry com TTL que devolvem a mensagem à fila principal e a DLQ. A exchange é declarada aqui, com os mesmos
 * argumentos do Núcleo (topic, durável, sem auto-delete): quem consome não pode depender de o Núcleo subir antes.
 */
@Configuration
public class ConsumerTopology {

    public static final String EXCHANGE = "core.events";
    public static final String QUEUE = "registrations.core";
    public static final String DLQ = QUEUE + ".dlq";
    public static final String RETRY_PREFIX = QUEUE + ".retry.";

    private static final List<String> ROUTING_KEYS = List.of("activity.published.v1", "activity.updated.v1",
            "organization.member-added.v1", "organization.member-removed.v1");

    public static String retryQueue(int attempt) {
        return RETRY_PREFIX + attempt;
    }

    /** "5s,30s,2m" -> [5s, 30s, 2m] */
    public static List<Duration> parseDelays(String delays) {
        return java.util.Arrays.stream(delays.split(",")).map(String::trim).map(DurationStyle::detectAndParse).toList();
    }

    @Bean
    TopicExchange coreEvents() {
        return new TopicExchange(EXCHANGE, true, false);
    }

    @Bean
    Declarables registrationsCoreTopology(TopicExchange coreEvents,
                                          @Value("${eventhub.consumer.retry-delays}") String retryDelays) {
        var declarables = new ArrayList<Declarable>();
        Queue main = QueueBuilder.durable(QUEUE).build();
        declarables.add(main);
        for (var key : ROUTING_KEYS) {
            Binding binding = BindingBuilder.bind(main).to(coreEvents).with(key);
            declarables.add(binding);
        }
        var delays = parseDelays(retryDelays);
        for (int i = 0; i < delays.size(); i++) {
            declarables.add(QueueBuilder.durable(retryQueue(i + 1))
                    .ttl((int) delays.get(i).toMillis())
                    .deadLetterExchange("")
                    .deadLetterRoutingKey(QUEUE)
                    .build());
        }
        declarables.add(QueueBuilder.durable(DLQ).build());
        return new Declarables(declarables);
    }
}
