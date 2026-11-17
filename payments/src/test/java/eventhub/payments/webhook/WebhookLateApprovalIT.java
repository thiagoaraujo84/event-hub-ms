package eventhub.payments.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/**
 * US4, T23 (FR-010): aprovação conferida no provedor de um pagamento já CANCELLED, REJECTED ou EXPIRED é registrada como
 * tardia (APPROVED e `payment.approved.v1`), para tratamento manual; Inscrições não confirma. APPROVED é definitivo.
 */
@ExtendWith(OutputCaptureExtension.class)
class WebhookLateApprovalIT extends IntegrationTestBase {

    private PaymentRow inState(String status) {
        var payment = chargeCreated("50.00");
        var reason = switch (status) {
            case "REJECTED" -> "'REFUSED'";
            case "EXPIRED" -> "'EXPIRED'";
            default -> "NULL";
        };
        jdbc.sql("UPDATE payment SET status = ?, version = 3, charge_removed_at = now(), failure_reason = " + reason
                + " WHERE id = ?").params(status, payment.id()).update();
        return payment;
    }

    @Test
    void aConfirmedLateApprovalIsRecordedFromEveryClosedState(CapturedOutput output) {
        for (var state : new String[] {"CANCELLED", "REJECTED", "EXPIRED"}) {
            var payment = inState(state);
            STUB.setCharge(payment.asaasPaymentId(), "RECEIVED", new BigDecimal("50.00"));
            var eventId = "evt_late_" + state;

            assertThat(webhook(webhookEvent(eventId, "PAYMENT_RECEIVED", payment.asaasPaymentId())).status())
                    .isEqualTo(200);

            assertThat(payment(payment.registrationId()).orElseThrow().status()).as(state).isEqualTo("APPROVED");
            var approved = outboxEnvelopes("payment.approved.v1").stream()
                    .filter(e -> e.get("aggregateId").asString().equals(payment.id().toString())).toList();
            assertThat(approved).hasSize(1);
            ContractValidators.assertValidEvent("payment.approved.v1", approved.get(0));
            assertThat(approved.get(0).get("aggregateVersion").asLong()).as("versão maior que a do resultado anterior")
                    .isEqualTo(4);
            assertThat(output.getAll()).contains("late_payment_recorded").contains(payment.registrationId().toString());
        }
    }

    @Test
    void aLateApprovalTheProviderDoesNotConfirmChangesNothing() {
        var unpaid = inState("REJECTED");
        var otherValue = inState("EXPIRED");
        STUB.setCharge(otherValue.asaasPaymentId(), "CONFIRMED", new BigDecimal("49.99"));

        webhook(webhookEvent("evt_unpaid", "PAYMENT_CONFIRMED", unpaid.asaasPaymentId()));
        webhook(webhookEvent("evt_value", "PAYMENT_CONFIRMED", otherValue.asaasPaymentId()));

        assertThat(payment(unpaid.registrationId()).orElseThrow().status()).isEqualTo("REJECTED");
        assertThat(payment(otherValue.registrationId()).orElseThrow().status()).isEqualTo("EXPIRED");
        assertThat(outboxEnvelopes("payment.approved.v1")).isEmpty();
    }

    @Test
    void anApprovedPaymentStaysApproved() {
        var payment = inState("CANCELLED");
        STUB.setCharge(payment.asaasPaymentId(), "RECEIVED", new BigDecimal("50.00"));
        webhook(webhookEvent("evt_first", "PAYMENT_RECEIVED", payment.asaasPaymentId()));

        webhook(webhookEvent("evt_overdue_after", "PAYMENT_OVERDUE", payment.asaasPaymentId()));
        awaitProcessed(expireRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID()));
        awaitProcessed(cancelRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID()));

        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("APPROVED");
        assertThat(outboxEnvelopes("payment.approved.v1")).hasSize(1);
        assertThat(outboxEnvelopes("payment.rejected.v1")).isEmpty();
    }
}
