package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.payments.support.IntegrationTestBase;

/**
 * US3 cenário 5 (FR-014): cadastro sem nome ou sem CPF/CNPJ, usuário inexistente ou dados recusados pelo provedor levam
 * a FAILED com PROFILE_INCOMPLETE já na primeira tentativa; o endereço é opcional (RF07). Nada do cadastro vai ao log.
 */
@ExtendWith(OutputCaptureExtension.class)
class ProfileIncompleteIT extends IntegrationTestBase {

    private static final String MARKER_NAME = "Fulaninho";
    private static final String MARKER_CPF = "39053344705";

    /** Cria no realm de teste um participante com os campos pedidos e devolve o `sub`. */
    private static UUID user(String json) throws Exception {
        var username = "s5-" + UUID.randomUUID() + "@eventhub.local";
        // o perfil do realm exige e-mail; os demais campos variam por teste
        adminPost("/admin/realms/" + REALM + "/users", json.formatted(username).replaceFirst("\\{",
                "{\"email\":\"" + username + "\",\"emailVerified\":true,"));
        var res = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(KEYCLOAK.getAuthServerUrl()
                        .replaceAll("/$", "") + "/admin/realms/" + REALM + "/users?exact=true&username=" + username))
                .header("Authorization", "Bearer " + adminToken()).GET().build(), HttpResponse.BodyHandlers.ofString());
        return UUID.fromString(JSON.readTree(res.body()).get(0).get("id").asString());
    }

    private void assertProfileIncomplete(UUID participant, CapturedOutput output) {
        var registration = UUID.randomUUID();
        requestPayment(UUID.randomUUID(), registration, participant, "50.00", inMinutes(15), UUID.randomUUID());

        awaitPaymentStatus(registration, "FAILED");
        assertThat(jdbc.sql("SELECT failure_reason FROM payment WHERE registration_id = ?").param(registration)
                .query(String.class).single()).isEqualTo("PROFILE_INCOMPLETE");
        var rejected = outboxEnvelopes("payment.rejected.v1");
        assertThat(rejected).hasSize(1);
        assertThat(rejected.get(0).get("payload").get("reason").asString()).isEqualTo("PROFILE_INCOMPLETE");
        assertThat(STUB.requests("POST /v3")).isZero();
        assertThat(output.getAll()).doesNotContain(MARKER_NAME).doesNotContain(MARKER_CPF)
                .doesNotContain("nova tentativa");
    }

    @Test
    void aProfileWithoutCpfFailsAtOnce(CapturedOutput output) throws Exception {
        assertProfileIncomplete(user("{\"username\":\"%s\",\"enabled\":true,\"firstName\":\"" + MARKER_NAME
                + "\",\"lastName\":\"Silva\",\"attributes\":{\"postalCode\":[\"01310100\"],\"address\":[\"Rua A\"],"
                + "\"addressNumber\":[\"1\"],\"province\":[\"Centro\"]}}"), output);
    }

    @Test
    void aProfileWithoutNameFailsAtOnce(CapturedOutput output) throws Exception {
        assertProfileIncomplete(user("{\"username\":\"%s\",\"enabled\":true,\"attributes\":{\"cpfCnpj\":[\""
                + MARKER_CPF + "\"]}}"), output);
    }

    @Test
    void anUnknownParticipantFailsAtOnce(CapturedOutput output) {
        assertProfileIncomplete(UUID.randomUUID(), output);
    }

    @Test
    void dataTheProviderRefusesFailsAtOnce(CapturedOutput output) {
        STUB.failNext("POST /v3/customers", 400);
        var registration = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

        awaitPaymentStatus(registration, "FAILED");
        assertThat(jdbc.sql("SELECT failure_reason FROM payment WHERE registration_id = ?").param(registration)
                .query(String.class).single()).isEqualTo("PROFILE_INCOMPLETE");
        assertThat(STUB.requests("POST /v3/customers")).isEqualTo(1);
        assertThat(STUB.requests("POST /v3/payments")).isZero();
        assertThat(output.getAll()).doesNotContain("nova tentativa");
    }

    @Test
    void anAddressIsOptional() throws Exception {
        var participant = user("""
                {"username":"%s","enabled":true,"firstName":"Sem","lastName":"Endereco",
                 "attributes":{"cpfCnpj":["52998224725"]}}
                """);
        var registration = UUID.randomUUID();

        requestPayment(UUID.randomUUID(), registration, participant, "50.00", inMinutes(15), UUID.randomUUID());

        awaitPaymentStatus(registration, "CHARGE_CREATED");
    }
}
