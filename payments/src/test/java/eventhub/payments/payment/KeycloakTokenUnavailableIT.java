package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import eventhub.payments.support.IntegrationTestBase;

/**
 * FR-013 da S5: erro 5xx do endpoint de token da service account é indisponibilidade. Esgotadas as tentativas, o
 * pagamento termina em FAILED (PROVIDER_UNAVAILABLE), sem DLQ. Contexto próprio, com um provider cujo token-uri é um
 * servidor que sempre responde 503 (o stub do Asaas não serve: confere a chave de API antes de aplicar a falha e
 * responderia 401); o `keycloak` da base prevalece sobre a subclasse, então a registration usa outro provider.
 */
class KeycloakTokenUnavailableIT extends IntegrationTestBase {

    private static final HttpServer UNAVAILABLE_TOKEN_ENDPOINT = unavailableTokenEndpoint();

    private static HttpServer unavailableTokenEndpoint() {
        try {
            var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void failingTokenEndpoint(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.registration.payments-service.provider", () -> "tokenfault");
        registry.add("spring.security.oauth2.client.provider.tokenfault.token-uri",
                () -> "http://localhost:" + UNAVAILABLE_TOKEN_ENDPOINT.getAddress().getPort() + "/token");
    }

    @AfterAll
    static void stopTokenEndpoint() {
        UNAVAILABLE_TOKEN_ENDPOINT.stop(0);
    }

    @AfterEach
    void drainDlq() {
        drain(dlq());
    }

    @Test
    void aServerErrorFromTheTokenEndpointEndsFailedWithoutTheDlq() {
        var registration = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

        awaitPaymentStatus(registration, "FAILED");
        assertThat(jdbc.sql("SELECT failure_reason FROM payment WHERE registration_id = ?").param(registration)
                .query(String.class).single()).isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(outboxEnvelopes("payment.rejected.v1")).hasSize(1);
        assertThat(rabbit.receive(dlq(), 1000)).as("o esgotamento não vai à DLQ").isNull();
        assertThat(STUB.requests("POST /v3/payments")).isZero();
    }
}
