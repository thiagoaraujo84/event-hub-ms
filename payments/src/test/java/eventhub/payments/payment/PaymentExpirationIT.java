package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.IntegrationTestBase;

/** US1, T31 (FR-016): `registration.expired.v1` cancela o pagamento como o cancelamento, sem cobrança pagável depois. */
class PaymentExpirationIT extends IntegrationTestBase {

    private boolean removedInStub(String asaasId) {
        for (var p : STUB.state().path("payments")) {
            if (p.path("id").asString().equals(asaasId)) {
                return p.path("deleted").asBoolean();
            }
        }
        return false;
    }

    private boolean chargeRemovedRecorded(UUID registration) {
        return jdbc.sql("SELECT charge_removed_at IS NOT NULL FROM payment WHERE registration_id = ?")
                .param(registration).query(Boolean.class).single();
    }

    @Test
    void aCreatedChargeIsRemovedWhenTheRegistrationExpires() {
        var registration = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());
        var created = awaitPaymentStatus(registration, "CHARGE_CREATED");

        expireRegistration(registration, PARTICIPANT, UUID.randomUUID());

        awaitPaymentStatus(registration, "CANCELLED");
        assertThat(removedInStub(created.asaasPaymentId())).isTrue();
        assertThat(chargeRemovedRecorded(registration)).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isZero();
    }

    @Test
    void aPaymentSkippedAfterTheDeadlineIsCancelledAndNoChargeIsEverCreated() {
        var registration = UUID.randomUUID();
        var expiresAt = inMinutes(15);
        clock.set(expiresAt.plusSeconds(1));
        awaitProcessed(requestPayment(registration, "50.00", expiresAt, UUID.randomUUID()));
        clock.reset();

        expireRegistration(registration, PARTICIPANT, UUID.randomUUID());
        awaitPaymentStatus(registration, "CANCELLED");
        awaitProcessed(requestPayment(UUID.randomUUID(), registration, PARTICIPANT, "50.00", inMinutes(15),
                UUID.randomUUID()));

        assertThat(STUB.requests("POST /v3/payments")).isZero();
        assertThat(chargeRemovedRecorded(registration)).isFalse();
    }

    @Test
    void anExpiryThatArrivesBeforeTheChargeRequestLeavesACancelledPayment() {
        var registration = UUID.randomUUID();
        expireRegistration(registration, PARTICIPANT, UUID.randomUUID());
        awaitPaymentStatus(registration, "CANCELLED");

        awaitProcessed(requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID()));

        assertThat(STUB.requests("POST /v3")).isZero();
        assertThat(payment(registration).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void finalStatesAreLeftAlone() {
        for (var state : new String[] {"APPROVED", "REJECTED", "EXPIRED", "FAILED"}) {
            var payment = chargeCreated("50.00");
            var reason = switch (state) {
                case "REJECTED" -> "'REFUSED'";
                case "EXPIRED" -> "'EXPIRED'";
                case "FAILED" -> "'PROVIDER_UNAVAILABLE'";
                default -> "NULL";
            };
            jdbc.sql("UPDATE payment SET status = ?, failure_reason = " + reason + " WHERE id = ?")
                    .params(state, payment.id()).update();

            awaitProcessed(expireRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID()));

            assertThat(payment(payment.registrationId()).orElseThrow().status()).as(state).isEqualTo(state);
        }
        assertThat(STUB.requests("DELETE")).isZero();
    }

    @Test
    void aRepeatedExpiryRemovesNothingAgain() {
        var payment = chargeCreated("50.00");
        expireRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID());
        awaitPaymentStatus(payment.registrationId(), "CANCELLED");

        awaitProcessed(expireRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID()));

        assertThat(STUB.requests("DELETE")).isEqualTo(1);
    }
}
