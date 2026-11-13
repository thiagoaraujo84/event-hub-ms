package eventhub.common.messaging;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Binding.DestinationType;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topologia de consumo do serviço (ADR-003): a fila de entrada (`eventhub.consumer.queue`) ligada às exchanges e chaves
 * de `eventhub.consumer.bindings` (`exchange:chave`, separados por vírgula), uma fila de retry com TTL por atraso de
 * `eventhub.consumer.retry-delays`, que devolve a mensagem à fila principal, e a DLQ. Só existe em serviço que consome.
 * As exchanges de eventos são criadas pelo provisionamento do broker (`infra/rabbitmq/provision.sh`): o consumidor só liga
 * a fila a elas, porque o usuário do serviço não pode declarar exchange alheia (FR-034). Retry, DLQ e a volta das filas
 * de retry à fila principal (dead-letter) passam pela exchange direta própria `<fila>.retry`, nunca pela exchange
 * padrão, que deixaria entregar em qualquer fila: o broker exige `write` na exchange de dead-letter ao declarar a fila.
 */
@Configuration
@ConditionalOnProperty("eventhub.consumer.queue")
public class ConsumerTopology {

    private final String queue;

    ConsumerTopology(@Value("${eventhub.consumer.queue}") String queue) {
        this.queue = queue;
    }

    public String queue() {
        return queue;
    }

    public String dlq() {
        return queue + ".dlq";
    }

    public String retryQueue(int attempt) {
        return queue + ".retry." + attempt;
    }

    /** Exchange direta própria do retry e da DLQ; a chave é o nome da fila de destino. */
    public String retryExchange() {
        return queue + ".retry";
    }

    /** "5s,30s,2m" -> [5s, 30s, 2m] */
    public static List<Duration> parseDelays(String delays) {
        return Arrays.stream(delays.split(",")).map(String::trim).map(DurationStyle::detectAndParse).toList();
    }

    @Bean
    Declarables consumerDeclarables(@Value("${eventhub.consumer.bindings}") String bindings,
                                    @Value("${eventhub.consumer.retry-delays}") String retryDelays) {
        var declarables = new ArrayList<Declarable>();
        Queue main = QueueBuilder.durable(queue).build();
        declarables.add(main);
        for (var entry : bindings.split(",")) {
            var parts = entry.trim().split(":", 2);
            declarables.add(new Binding(queue, DestinationType.QUEUE, parts[0], parts[1], null));
        }
        var retry = new DirectExchange(retryExchange(), true, false);
        declarables.add(retry);
        declarables.add(BindingBuilder.bind(main).to(retry).with(queue));
        var delays = parseDelays(retryDelays);
        for (int i = 0; i < delays.size(); i++) {
            var retryQueue = QueueBuilder.durable(retryQueue(i + 1))
                    .ttl((int) delays.get(i).toMillis())
                    .deadLetterExchange(retryExchange())
                    .deadLetterRoutingKey(queue)
                    .build();
            declarables.add(retryQueue);
            declarables.add(BindingBuilder.bind(retryQueue).to(retry).with(retryQueue.getName()));
        }
        var dlq = QueueBuilder.durable(dlq()).build();
        declarables.add(dlq);
        declarables.add(BindingBuilder.bind(dlq).to(retry).with(dlq.getName()));
        return new Declarables(declarables);
    }
}
