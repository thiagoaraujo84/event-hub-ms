package eventhub.common.outbox;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.amqp.autoconfigure.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Exchange de eventos do serviço (`eventhub.outbox.exchange`; topic, durável) e o agendamento do publicador. Confirms,
 * returns e mandatory vêm do application.yml de cada serviço (ADR-006).
 */
@Configuration
@EnableScheduling
class OutboxConfig {

    /** O publicador lê o return pelo CorrelationData; sem callback o template registraria um WARN por mensagem. */
    @Bean
    RabbitTemplateCustomizer returnsCallback() {
        return template -> template.setReturnsCallback(returned -> { });
    }

    @Bean
    TopicExchange serviceEvents(@Value("${eventhub.outbox.exchange}") String exchange) {
        return new TopicExchange(exchange, true, false);
    }
}
