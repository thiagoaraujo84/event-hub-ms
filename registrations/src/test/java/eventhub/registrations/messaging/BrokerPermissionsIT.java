package eventhub.registrations.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import org.junit.jupiter.api.Test;

import eventhub.registrations.support.IntegrationTestBase;

/** FR-034, SC-009: com a credencial do serviço, o broker recusa publicar fora da própria exchange. */
class BrokerPermissionsIT extends IntegrationTestBase {

    private static Connection connect() throws Exception {
        var factory = new ConnectionFactory();
        factory.setHost(RABBIT.getHost());
        factory.setPort(RABBIT.getAmqpPort());
        factory.setUsername("registrations");
        factory.setPassword(BROKER_PASSWORD);
        return factory.newConnection();
    }

    /** Publica com confirmação: uma publicação recusada fecha o canal com ACCESS_REFUSED. */
    private static void publish(Channel channel, String exchange, String routingKey) throws Exception {
        channel.confirmSelect();
        channel.basicPublish(exchange, routingKey, null, "{}".getBytes(StandardCharsets.UTF_8));
        channel.waitForConfirmsOrDie(5_000);
    }

    @Test
    void theServiceUserPublishesOnlyOnItsOwnExchange() throws Exception {
        try (var connection = connect()) {
            var channel = connection.createChannel();
            publish(channel, "registrations.events", "it.permissions");
            assertThat(channel.isOpen()).isTrue();
        }
    }

    @Test
    void publishingOnAnotherServiceExchangeIsRefused() throws Exception {
        try (var connection = connect()) {
            for (var exchange : List.of("core.events", "payments.events")) {
                var channel = connection.createChannel();
                assertThatThrownBy(() -> publish(channel, exchange, "payment.approved.v1"))
                        .as(exchange).hasStackTraceContaining("ACCESS_REFUSED");
            }
        }
    }

    @Test
    void deliveringStraightToAQueueThroughTheDefaultExchangeIsRefused() throws Exception {
        try (var connection = connect()) {
            var channel = connection.createChannel();
            assertThatThrownBy(() -> publish(channel, "", "registrations.core")).hasStackTraceContaining("ACCESS_REFUSED");
        }
    }
}
