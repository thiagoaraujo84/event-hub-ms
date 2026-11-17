package eventhub.payments.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.common.outbox.OutboxPublisher;
import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/**
 * US3, T04 (lado Pagamentos): o webhook conferido no provedor aprova e grava `payment.approved.v1`; com o broker fora, a
 * aprovação é persistida e publicada depois (US7, cenário 5; T15, T29).
 */
@ExtendWith(OutputCaptureExtension.class)
class WebhookApprovalIT extends IntegrationTestBase {

    @Autowired
    OutboxPublisher publisher;

    @Test
    void aConfirmedChargeIsApprovedAndPublishesPaymentApproved(CapturedOutput output) throws Exception {
        var registration = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), correlation);
        var created = awaitPaymentStatus(registration, "CHARGE_CREATED");

        assertThat(STUB.pay(created.asaasPaymentId())).isEqualTo(200);

        var approved = payment(registration).orElseThrow();
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.version()).isEqualTo(3);
        var events = outboxEnvelopes("payment.approved.v1");
        assertThat(events).hasSize(1);
        var event = events.get(0);
        ContractValidators.assertValidEvent("payment.approved.v1", event);
        assertThat(event.path("aggregateId").asString()).isEqualTo(approved.id().toString());
        assertThat(event.path("aggregateVersion").asLong()).isEqualTo(3);
        assertThat(event.path("correlationId").asString()).isEqualTo(correlation.toString());
        assertThat(event.path("payload").path("registrationId").asString()).isEqualTo(registration.toString());
        assertThat(event.path("payload").path("paymentId").asString()).isEqualTo(approved.id().toString());
        assertThat(event.path("payload").path("amount").asString()).isEqualTo("50.00");
        assertThat(jdbc.sql("SELECT result FROM webhook_event").query(String.class).single()).isEqualTo("APPROVED");
        assertThat(output.getAll()).contains(correlation.toString()).contains("Pagamento aprovado");

        var query = call("GET", "/api/registrations/" + registration + "/payment", token("participant"), null);
        assertThat(query.json().path("status").asString()).isEqualTo("APPROVED");
        assertThat(query.json().path("invoiceUrl").asString()).isEqualTo(created.invoiceUrl());
    }

    @Test
    void withTheBrokerDownTheApprovalIsSavedAnsweredAndPublishedLater() {
        var payment = chargeCreated("50.00");
        STUB.setCharge(payment.asaasPaymentId(), "CONFIRMED", new BigDecimal("50.00"));
        var inspection = "it." + UUID.randomUUID();
        admin.declareQueue(new Queue(inspection, false, false, false));
        admin.declareBinding(BindingBuilder.bind(new Queue(inspection)).to(new TopicExchange("payments.events")).with("#"));
        var docker = RABBIT.getDockerClient();
        try {
            docker.pauseContainerCmd(RABBIT.getContainerId()).exec();
            Response res;
            try {
                res = webhook(webhookEvent("evt_broker_down", "PAYMENT_CONFIRMED", payment.asaasPaymentId()));
            } finally {
                docker.unpauseContainerCmd(RABBIT.getContainerId()).exec();
            }

            assertThat(res.status()).isEqualTo(200);
            assertThat(payment(payment.registrationId()).orElseThrow().status()).isEqualTo("APPROVED");
            assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'payment.approved.v1' AND published_at IS NULL")
                    .query(Long.class).single()).isEqualTo(1L);
            Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
                publisher.publishPending();
                assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single())
                        .isZero();
            });
            assertThat(rabbit.receive(inspection, 5000).getMessageProperties().getReceivedRoutingKey())
                    .isEqualTo("payment.approved.v1");
        } finally {
            admin.deleteQueue(inspection);
        }
    }

    @Test
    void aReceivedEventAlsoApprovesAndTheResponseFollowsTheContract() {
        var registration = UUID.randomUUID();
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());
        var created = awaitPaymentStatus(registration, "CHARGE_CREATED");
        STUB.setCharge(created.asaasPaymentId(), "RECEIVED", new BigDecimal("50.00"));

        var res = webhook(webhookEvent("evt_received_1", "PAYMENT_RECEIVED", created.asaasPaymentId()));

        assertThat(res.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("POST", "/api/webhooks/asaas", res.status(), res.contentType(), res.body());
        assertThat(payment(registration).orElseThrow().status()).isEqualTo("APPROVED");
        assertThat(outboxEnvelopes("payment.approved.v1")).hasSize(1);
    }
}
