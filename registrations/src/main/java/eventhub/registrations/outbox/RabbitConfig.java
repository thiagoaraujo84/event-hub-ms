package eventhub.registrations.outbox;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.boot.amqp.autoconfigure.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** ponytail: cópia do Núcleo; extrair para um módulo `common/` quando Pagamentos (S4) precisar do mesmo código. Exchange `registrations.events` (topic, durável). Confirms, returns e mandatory vêm de application.yml (ADR-006). */
@Configuration
@EnableScheduling
class RabbitConfig {

    static final String EXCHANGE = "registrations.events";

    /** O publicador lê o return pelo CorrelationData; sem callback o template registraria um WARN por mensagem. */
    @Bean
    RabbitTemplateCustomizer returnsCallback() {
        return template -> template.setReturnsCallback(returned -> { });
    }

    @Bean
    TopicExchange registrationsEvents() {
        return new TopicExchange(EXCHANGE, true, false);
    }
}
