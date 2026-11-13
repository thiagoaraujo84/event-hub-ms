package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/** FR-020: o dono consulta o pagamento da própria inscrição; o link só existe em CHARGE_CREATED e APPROVED. */
class PaymentQueryIT extends IntegrationTestBase {

    private UUID insert(UUID participant, String status, String amount, String asaasId, String invoiceUrl) {
        var registration = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO payment (id, registration_id, participant_id, amount, expires_at, status, asaas_payment_id,
                    invoice_url, version, correlation_id)
                VALUES (?, ?, ?, CAST(? AS numeric), CASE WHEN CAST(? AS text) IS NULL THEN NULL ELSE now() + interval '10 minutes' END,
                    ?, ?, ?, 1, ?)
                """).params(UUID.randomUUID(), registration, participant, amount, amount, status, asaasId, invoiceUrl,
                UUID.randomUUID()).update();
        return registration;
    }

    private Response get(String registrationId, String token) {
        var res = call("GET", "/api/registrations/" + registrationId + "/payment", token, null);
        ContractValidators.assertValidResponse("GET", "/api/registrations/" + registrationId + "/payment", res.status(),
                res.contentType(), res.body());
        return res;
    }

    @Test
    void inPreparationThereIsNoLink() {
        var registration = insert(PARTICIPANT, "PENDING_CREATION", "50.00", null, null);

        var res = get(registration.toString(), token("participant"));

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("status").asString()).isEqualTo("PENDING_CREATION");
        assertThat(res.json().path("amount").asString()).isEqualTo("50.00");
        assertThat(res.json().has("expiresAt")).isTrue();
        assertThat(res.json().has("invoiceUrl")).isFalse();
    }

    @Test
    void withTheChargeCreatedTheOwnerGetsTheLink() {
        var registration = insert(PARTICIPANT, "CHARGE_CREATED", "50.00", "pay_9", "http://stub/i/pay_9");

        var res = get(registration.toString(), token("participant"));

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().path("registrationId").asString()).isEqualTo(registration.toString());
        assertThat(res.json().path("status").asString()).isEqualTo("CHARGE_CREATED");
        assertThat(res.json().path("invoiceUrl").asString()).isEqualTo("http://stub/i/pay_9");
    }

    @Test
    void aCancelledPaymentHasNoLinkAndOneRegisteredBeforeTheRequestHasNoAmountEither() {
        var withCharge = insert(PARTICIPANT, "CANCELLED", "50.00", "pay_8", "http://stub/i/pay_8");
        var early = insert(PARTICIPANT, "CANCELLED", null, null, null);

        var cancelled = get(withCharge.toString(), token("participant")).json();
        assertThat(cancelled.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(cancelled.has("invoiceUrl")).isFalse();
        var bare = get(early.toString(), token("participant")).json();
        assertThat(bare.has("amount")).isFalse();
        assertThat(bare.has("expiresAt")).isFalse();
    }

    @Test
    void someoneElsesAndAnUnknownRegistrationAreTheSame404() {
        var others = insert(UUID.randomUUID(), "CHARGE_CREATED", "50.00", "pay_7", "http://stub/i/pay_7");

        var other = get(others.toString(), token("participant"));
        var unknown = get(UUID.randomUUID().toString(), token("participant"));

        assertThat(other.status()).isEqualTo(404);
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(other.json().path("type").asString()).endsWith("/not-found");
        assertThat(other.json().path("detail").asString()).isEqualTo(unknown.json().path("detail").asString());
    }

    @Test
    void aNonUuidIdentifierIs400() {
        var res = get("nao-e-uuid", token("participant"));

        assertThat(res.status()).isEqualTo(400);
        assertThat(res.json().path("type").asString()).endsWith("/validation");
    }
}
