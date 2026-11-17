package eventhub.common.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;

/** R6 da S5: a última tentativa é reconhecida pelo cabeçalho `x-attempt`, contado pelo próprio retry. */
class ConsumerRetryTest {

    private final ConsumerRetry retry = new ConsumerRetry(null, new ConsumerTopology("q"), "5s,30s,2m");

    private static Message attempt(Integer attempt) {
        var builder = MessageBuilder.withBody("{}".getBytes());
        if (attempt != null) {
            builder.setHeader(ConsumerRetry.ATTEMPT_HEADER, attempt);
        }
        return builder.build();
    }

    @Test
    void onlyTheDeliveryAfterAllRetriesIsTheLast() {
        assertThat(retry.lastAttempt(attempt(null))).isFalse();
        assertThat(retry.lastAttempt(attempt(1))).isFalse();
        assertThat(retry.lastAttempt(attempt(2))).isFalse();
        assertThat(retry.lastAttempt(attempt(3))).isTrue();
        assertThat(retry.lastAttempt(attempt(4))).isTrue();
    }
}
