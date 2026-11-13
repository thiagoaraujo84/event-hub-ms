package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.IntegrationTestBase;

/**
 * FR-019, Edge Case "Keycloak indisponível": com o Keycloak travado, a leitura do cadastro estoura o timeout e o pedido
 * de cobrança segue o retry e a DLQ, sem pagamento gravado nem chamada ao provedor.
 */
class KeycloakUnavailableIT extends IntegrationTestBase {

    @Test
    void aStuckKeycloakSendsTheChargeRequestThroughRetryToTheDlq() {
        var registration = UUID.randomUUID();
        var docker = KEYCLOAK.getDockerClient();
        docker.pauseContainerCmd(KEYCLOAK.getContainerId()).exec();
        try {
            requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

            awaitDlq();
        } finally {
            docker.unpauseContainerCmd(KEYCLOAK.getContainerId()).exec();
        }

        assertThat(payment(registration)).isEmpty();
        assertThat(STUB.requests("POST /v3")).isZero();
    }
}
