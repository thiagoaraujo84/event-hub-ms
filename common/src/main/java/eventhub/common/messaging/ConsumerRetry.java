package eventhub.common.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Retry com backoff e DLQ do consumidor (ADR-003): ao falhar, republica a mensagem, com os cabeçalhos, na próxima
 * fila de retry, pela exchange `<fila>.retry` do próprio consumidor, e confirma a original; esgotadas as tentativas,
 * publica na DLQ. A tentativa é contada pelo cabeçalho próprio `x-attempt`: o RabbitMQ não preserva o `x-death` numa mensagem republicada pelo cliente
 * (o contador ficava preso na segunda tentativa). O log traz só `messageId`, `type` e a classe da exceção.
 */
@Component
@ConditionalOnProperty("eventhub.consumer.queue")
public class ConsumerRetry {

    static final String ATTEMPT_HEADER = "x-attempt";

    private static final Logger log = LoggerFactory.getLogger(ConsumerRetry.class);

    private final RabbitTemplate rabbit;
    private final ConsumerTopology topology;
    private final int maxRetries;

    ConsumerRetry(RabbitTemplate rabbit, ConsumerTopology topology,
                  @Value("${eventhub.consumer.retry-delays}") String retryDelays) {
        this.rabbit = rabbit;
        this.topology = topology;
        this.maxRetries = ConsumerTopology.parseDelays(retryDelays).size();
    }

    public void fail(Message message, Exception cause) {
        var props = message.getMessageProperties();
        var attempts = attempts(message);
        var type = props.getReceivedRoutingKey();
        if (attempts < maxRetries) {
            log.warn("Falha ao consumir, nova tentativa {} de {}: type={} messageId={} causa={}", attempts + 1,
                    maxRetries, type, props.getMessageId(), cause.getClass().getName());
            rabbit.send(topology.retryExchange(), topology.retryQueue(attempts + 1),
                    MessageBuilder.fromMessage(message).setHeader(ATTEMPT_HEADER, attempts + 1).build());
        } else {
            log.error("Tentativas esgotadas, mensagem enviada à DLQ: type={} messageId={} causa={}", type,
                    props.getMessageId(), cause.getClass().getName());
            rabbit.send(topology.retryExchange(), topology.dlq(),
                    MessageBuilder.fromMessage(message).setHeader(ATTEMPT_HEADER, attempts).build());
        }
    }

    /** Se esta entrega já é a última: falhando, iria à DLQ. O chamador pode dar outro destino final a ela. */
    public boolean lastAttempt(Message message) {
        return attempts(message) >= maxRetries;
    }

    private static int attempts(Message message) {
        return message.getMessageProperties().getHeader(ATTEMPT_HEADER) instanceof Number n ? n.intValue() : 0;
    }
}
