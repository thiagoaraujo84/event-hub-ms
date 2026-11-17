package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.IntegrationTestBase;

/**
 * FR-019, Edge Case "Keycloak indisponível"; FR-012 e FR-013 da S5: com o Keycloak travado, a leitura do cadastro estoura
 * o timeout em todas as tentativas e o pagamento vai a FAILED (PROVIDER_UNAVAILABLE), sem DLQ nem chamada ao provedor.
 */
class KeycloakUnavailableIT extends IntegrationTestBase {

    @Test
    void aStuckKeycloakEndsFailedAfterTheRetries() {
        var registration = UUID.randomUUID();
        var docker = KEYCLOAK.getDockerClient();
        docker.pauseContainerCmd(KEYCLOAK.getContainerId()).exec();
        try {
            requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

            awaitPaymentStatus(registration, "FAILED");
        } finally {
            docker.unpauseContainerCmd(KEYCLOAK.getContainerId()).exec();
        }

        assertThat(jdbc.sql("SELECT failure_reason FROM payment WHERE registration_id = ?").param(registration)
                .query(String.class).single()).isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(rabbit.receive(dlq(), 500)).isNull();
        assertThat(STUB.requests("POST /v3")).isZero();
    }
}
