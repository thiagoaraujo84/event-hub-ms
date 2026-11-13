package eventhub.payments.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

import eventhub.payments.support.IntegrationTestBase;

/** FR-024: aprovações simultâneas da mesma cobrança produzem uma transição e um evento; APPROVED é definitivo. */
class WebhookConcurrencyIT extends IntegrationTestBase {

    @Test
    void confirmedAndReceivedAtTheSameTimeApproveOnce() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 15; i++) {
                var round = i;
                var payment = chargeCreated("50.00");
                STUB.setCharge(payment.asaasPaymentId(), "RECEIVED", new BigDecimal("50.00"));
                var start = new CountDownLatch(1);
                var a = pool.submit(() -> {
                    start.await();
                    return webhook(webhookEvent("evt_c_" + round, "PAYMENT_CONFIRMED", payment.asaasPaymentId())).status();
                });
                var b = pool.submit(() -> {
                    start.await();
                    return webhook(webhookEvent("evt_r_" + round, "PAYMENT_RECEIVED", payment.asaasPaymentId())).status();
                });
                start.countDown();
                assertThat(a.get()).isEqualTo(200);
                assertThat(b.get()).isEqualTo(200);

                assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("APPROVED");
                assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'payment.approved.v1' AND aggregate_id = ?")
                        .param(payment.id().toString()).query(Long.class).single()).as("rodada %d", round).isEqualTo(1);
            }
        }
    }

    @Test
    void anApprovedPaymentDoesNotChangeWithLaterWebhooks() {
        var payment = chargeCreated("50.00");
        STUB.setCharge(payment.asaasPaymentId(), "CONFIRMED", new BigDecimal("50.00"));
        webhook(webhookEvent("evt_first", "PAYMENT_CONFIRMED", payment.asaasPaymentId()));

        assertThat(webhook(webhookEvent("evt_overdue_after", "PAYMENT_OVERDUE", payment.asaasPaymentId())).status())
                .isEqualTo(200);
        assertThat(webhook(webhookEvent("evt_received_after", "PAYMENT_RECEIVED", payment.asaasPaymentId())).status())
                .isEqualTo(200);

        assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("APPROVED");
        assertThat(outboxEnvelopes("payment.approved.v1")).hasSize(1);
    }
}
