package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.IntegrationTestBase;

/** T26: um único cliente no provedor por participante, reutilizado entre cobranças. */
class AsaasCustomerIT extends IntegrationTestBase {

    private long customersOf(UUID participant) {
        var count = 0L;
        for (var c : STUB.state().path("customers")) {
            if (c.path("externalReference").asString().equals(participant.toString())) {
                count++;
            }
        }
        return count;
    }

    @Test
    void twoPaidRegistrationsOfTheSameParticipantShareOneCustomer() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        requestPayment(first, "50.00", inMinutes(15), UUID.randomUUID());
        awaitPaymentStatus(first, "CHARGE_CREATED");
        requestPayment(second, "30.00", inMinutes(15), UUID.randomUUID());
        awaitPaymentStatus(second, "CHARGE_CREATED");

        assertThat(customersOf(PARTICIPANT)).isEqualTo(1);
        assertThat(STUB.requests("POST /v3/customers")).isEqualTo(1);
        var customer = STUB.state().path("customers").get(0);
        assertThat(customer.path("notificationDisabled").asBoolean()).as("o provedor não notifica o pagador").isTrue();
        assertThat(jdbc.sql("SELECT asaas_customer_id FROM asaas_customer WHERE participant_id = ?").param(PARTICIPANT)
                .query(String.class).single()).isEqualTo(customer.path("id").asString());
    }

    @Test
    void aCustomerCreatedByAnEarlierAttemptWithoutALocalLinkIsReused() throws Exception {
        var created = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(STUB.baseUrl() + "/customers"))
                .header("access_token", API_KEY).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"name\":\"x\",\"externalReference\":\"" + PARTICIPANT + "\",\"notificationDisabled\":true}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        var existingId = JSON.readTree(created.body()).path("id").asString();
        var before = STUB.requests("POST /v3/customers");

        var registration = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());
        awaitPaymentStatus(registration, "CHARGE_CREATED");

        assertThat(STUB.requests("POST /v3/customers")).isEqualTo(before);
        assertThat(customersOf(PARTICIPANT)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT asaas_customer_id FROM asaas_customer WHERE participant_id = ?").param(PARTICIPANT)
                .query(String.class).single()).isEqualTo(existingId);
    }
}
