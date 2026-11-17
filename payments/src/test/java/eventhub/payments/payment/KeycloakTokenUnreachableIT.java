package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import eventhub.payments.support.IntegrationTestBase;

/**
 * FR-013 da S5: endpoint de token inalcançável (conexão recusada) é indisponibilidade. Esgotadas as tentativas, o
 * pagamento termina em FAILED (PROVIDER_UNAVAILABLE), sem DLQ. Contexto próprio, com o token-uri numa porta fechada.
 */
class KeycloakTokenUnreachableIT extends IntegrationTestBase {

    @DynamicPropertySource
    static void closedTokenPort(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.registration.payments-service.provider", () -> "tokenfault");
        registry.add("spring.security.oauth2.client.provider.tokenfault.token-uri", () -> "http://localhost:1/token");
    }

    @AfterEach
    void drainDlq() {
        drain(dlq());
    }

    @Test
    void aClosedTokenPortEndsFailedWithoutTheDlq() {
        var registration = UUID.randomUUID();

        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

        awaitPaymentStatus(registration, "FAILED");
        assertThat(jdbc.sql("SELECT failure_reason FROM payment WHERE registration_id = ?").param(registration)
                .query(String.class).single()).isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(outboxEnvelopes("payment.rejected.v1")).hasSize(1);
        assertThat(rabbit.receive(dlq(), 1000)).as("o esgotamento não vai à DLQ").isNull();
    }
}
