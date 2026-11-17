package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import eventhub.payments.support.IntegrationTestBase;

/**
 * FR-013 da S5: credencial errada da service account não é indisponibilidade. O pedido segue o retry e a DLQ, sem
 * FAILED, e a expiração libera a vaga. Contexto próprio, com um client id que o Keycloak não conhece (`invalid_client`);
 * o segredo não serve para isso, porque a base o registra e prevalece.
 */
class KeycloakCredentialIT extends IntegrationTestBase {

    @DynamicPropertySource
    static void unknownClient(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.registration.payments-service.client-id", () -> "cliente-inexistente");
    }

    @AfterEach
    void drainDlq() {
        drain(dlq());
    }

    @Test
    void aWrongServiceAccountCredentialGoesToTheDlqWithoutFailingThePayment() {
        var registration = UUID.randomUUID();

        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

        awaitDlq();
        assertThat(payment(registration)).isEmpty();
        assertThat(outboxEnvelopes("payment.rejected.v1")).isEmpty();
        assertThat(STUB.requests("POST /v3")).isZero();
    }
}
