package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.IntegrationTestBase;

/** US5, FR-025 e FR-026: `registration.cancelled.v1` cancela o pagamento e nunca deixa cobrança pagável. */
class PaymentCancellationIT extends IntegrationTestBase {

    private boolean removedInStub(String asaasId) {
        for (var p : STUB.state().path("payments")) {
            if (p.path("id").asString().equals(asaasId)) {
                return p.path("deleted").asBoolean();
            }
        }
        return false;
    }

    @Test
    void aCreatedChargeIsRemovedAndThePaymentEndsCancelledWithoutLinkOrEvent() {
        var registration = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());
        var created = awaitPaymentStatus(registration, "CHARGE_CREATED");

        cancelRegistration(registration, PARTICIPANT, UUID.randomUUID());

        awaitPaymentStatus(registration, "CANCELLED");
        assertThat(removedInStub(created.asaasPaymentId())).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isZero();
        var query = call("GET", "/api/registrations/" + registration + "/payment", token("participant"), null).json();
        assertThat(query.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(query.has("invoiceUrl")).isFalse();
    }

    @Test
    void aPaymentStillInPreparationIsCancelledAndNoChargeIsEverCreated() {
        var registration = UUID.randomUUID();
        var expiresAt = inMinutes(15);
        // pedido processado depois do prazo fica PENDING_CREATION sem chamar o provedor
        clock.set(expiresAt.plusSeconds(1));
        awaitProcessed(requestPayment(registration, "50.00", expiresAt, UUID.randomUUID()));
        clock.reset();

        cancelRegistration(registration, PARTICIPANT, UUID.randomUUID());
        awaitPaymentStatus(registration, "CANCELLED");
        awaitProcessed(requestPayment(UUID.randomUUID(), registration, PARTICIPANT, "50.00", inMinutes(15),
                UUID.randomUUID()));

        assertThat(STUB.requests("POST /v3/payments")).isZero();
        assertThat(payment(registration).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void aCancellationThatArrivesFirstLeavesACancelledPaymentAndTheLateRequestIsIgnored() {
        var registration = UUID.randomUUID();
        cancelRegistration(registration, PARTICIPANT, UUID.randomUUID());
        var cancelled = awaitPaymentStatus(registration, "CANCELLED");
        assertThat(cancelled.amount()).isNull();
        assertThat(cancelled.expiresAt()).isNull();

        awaitProcessed(requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID()));

        assertThat(STUB.requests("POST /v3")).isZero();
        assertThat(payment(registration).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void anApprovedPaymentStaysApprovedAndNothingIsRemoved() {
        var payment = chargeCreated("50.00");
        STUB.setCharge(payment.asaasPaymentId(), "CONFIRMED", new BigDecimal("50.00"));
        webhook(webhookEvent("evt_paid", "PAYMENT_CONFIRMED", payment.asaasPaymentId()));

        awaitProcessed(cancelRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID()));

        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("APPROVED");
        assertThat(STUB.requests("DELETE")).isZero();
    }

    @Test
    void aRepeatedCancellationRemovesNothingAgain() {
        var payment = chargeCreated("50.00");
        cancelRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID());
        awaitPaymentStatus(payment.registrationId(), "CANCELLED");

        awaitProcessed(cancelRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID()));

        assertThat(STUB.requests("DELETE /v3/payments/")).isEqualTo(1);
    }

    @Test
    void aFailedRemovalIsRetriedAndAnAlreadyRemovedChargeCountsAsRemoved() throws Exception {
        var failing = chargeCreated("50.00");
        STUB.failNext("DELETE /v3/payments/", 500);
        cancelRegistration(failing.registrationId(), PARTICIPANT, UUID.randomUUID());
        awaitPaymentStatus(failing.registrationId(), "CANCELLED");
        assertThat(removedInStub(failing.asaasPaymentId())).isTrue();

        var gone = chargeCreated("50.00");
        java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                STUB.baseUrl() + "/payments/" + gone.asaasPaymentId())).header("access_token", API_KEY).DELETE().build(),
                java.net.http.HttpResponse.BodyHandlers.discarding());
        cancelRegistration(gone.registrationId(), PARTICIPANT, UUID.randomUUID());
        awaitPaymentStatus(gone.registrationId(), "CANCELLED");
        assertThat(rabbit.receive(dlq())).isNull();
    }
}
