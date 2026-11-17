package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.payments.support.IntegrationTestBase;

/**
 * FR-016 e clarificação de 2026-11-13: o provedor recusa remover a cobrança porque ela já foi paga. O pagamento fica
 * CHARGE_CREATED, sem DLQ, à espera do webhook de aprovação; vale para a expiração e para o cancelamento (muda a S4).
 */
@ExtendWith(OutputCaptureExtension.class)
class ChargeAlreadyPaidIT extends IntegrationTestBase {

    @AfterEach
    void drainDlq() {
        drain(dlq());
    }

    private void paidAndRefusingRemoval(Function<PaymentRow, UUID> settle, CapturedOutput output) {
        var payment = chargeCreated("50.00");
        STUB.setCharge(payment.asaasPaymentId(), "RECEIVED", new BigDecimal("50.00"));
        STUB.failNext("DELETE /v3/payments/", 400);

        awaitProcessed(settle.apply(payment));

        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("CHARGE_CREATED");
        assertThat(output.getAll()).contains("charge_already_paid").contains(payment.registrationId().toString());
        assertThat(rabbit.receive(dlq(), 500)).isNull();
    }

    @Test
    void anExpiryOfAPaidChargeWaitsForTheApproval(CapturedOutput output) {
        paidAndRefusingRemoval(p -> expireRegistration(p.registrationId(), PARTICIPANT, UUID.randomUUID()), output);
    }

    @Test
    void aCancellationOfAPaidChargeWaitsForTheApproval(CapturedOutput output) {
        paidAndRefusingRemoval(p -> cancelRegistration(p.registrationId(), PARTICIPANT, UUID.randomUUID()), output);
    }

    @Test
    void aRefusedRemovalOfAnUnpaidChargeKeepsRetryingUntilTheDlq() {
        var payment = chargeCreated("50.00");
        for (int i = 0; i < 4; i++) {
            STUB.failNext("DELETE /v3/payments/", 400);
        }

        expireRegistration(payment.registrationId(), PARTICIPANT, UUID.randomUUID());

        awaitDlq();
        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("CHARGE_CREATED");
    }
}
