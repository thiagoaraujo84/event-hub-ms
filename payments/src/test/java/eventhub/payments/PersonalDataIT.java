package eventhub.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.common.outbox.OutboxPublisher;
import eventhub.payments.support.IntegrationTestBase;

/**
 * T21 e T26: depois do fluxo completo (cobrança, webhook, cancelamento e, na S5, FAILED por indisponibilidade e por
 * cadastro recusado, recusa pelo webhook, remoção recusada de cobrança paga e DLQ), nome, CPF, endereço e e-mail do
 * participante de seed não estão no banco de Pagamentos, nos logs nem nas mensagens; os segredos também não.
 */
@ExtendWith(OutputCaptureExtension.class)
class PersonalDataIT extends IntegrationTestBase {

    private static final String[] PERSONAL = {"Paula", "Participante", "52998224725", "Avenida Paulista", "01310100",
            "Bela Vista", "participant@eventhub.local"};

    @Autowired
    OutboxPublisher publisher;

    @Test
    void theFullFlowLeavesNoPersonalDataOrSecretAnywhereInPayments(CapturedOutput out) throws Exception {
        var inspection = "it." + UUID.randomUUID();
        admin.declareQueue(new Queue(inspection, false, false, false));
        admin.declareBinding(BindingBuilder.bind(new Queue(inspection)).to(new TopicExchange("payments.events")).with("#"));
        try {
            var paid = UUID.randomUUID();
            requestPayment(paid, "50.00", inMinutes(15), UUID.randomUUID());
            STUB.pay(awaitPaymentStatus(paid, "CHARGE_CREATED").asaasPaymentId());
            var cancelled = UUID.randomUUID();
            requestPayment(cancelled, "50.00", inMinutes(15), UUID.randomUUID());
            awaitPaymentStatus(cancelled, "CHARGE_CREATED");
            cancelRegistration(cancelled, PARTICIPANT, UUID.randomUUID());
            awaitPaymentStatus(cancelled, "CANCELLED");
            // S5: provedor fora em todas as tentativas (FAILED), recusa pelo webhook, remoção recusada de cobrança paga
            // e cadastro recusado pelo provedor; nem as mensagens de erro do provedor nem os eventos levam dados
            var unavailable = UUID.randomUUID();
            for (int i = 0; i < 4; i++) {
                STUB.failNext("POST /v3/payments", 500);
            }
            requestPayment(unavailable, "50.00", inMinutes(15), UUID.randomUUID());
            awaitPaymentStatus(unavailable, "FAILED");
            var refused = UUID.randomUUID();
            requestPayment(refused, "50.00", inMinutes(15), UUID.randomUUID());
            STUB.deliverEvent(awaitPaymentStatus(refused, "CHARGE_CREATED").asaasPaymentId(),
                    "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED");
            awaitPaymentStatus(refused, "REJECTED");
            var alreadyPaid = UUID.randomUUID();
            requestPayment(alreadyPaid, "50.00", inMinutes(15), UUID.randomUUID());
            var paidCharge = awaitPaymentStatus(alreadyPaid, "CHARGE_CREATED").asaasPaymentId();
            STUB.setCharge(paidCharge, "RECEIVED", new java.math.BigDecimal("50.00"));
            STUB.failNext("DELETE /v3/payments/", 400);
            awaitProcessed(expireRegistration(alreadyPaid, PARTICIPANT, UUID.randomUUID()));
            jdbc.sql("DELETE FROM asaas_customer").update();
            STUB.reset();
            STUB.failNext("POST /v3/customers", 400);
            var incomplete = UUID.randomUUID();
            requestPayment(incomplete, "50.00", inMinutes(15), UUID.randomUUID());
            awaitPaymentStatus(incomplete, "FAILED");
            // um pedido que vai à DLQ (erro de configuração): nem a mensagem de erro nem os cabeçalhos levam dados
            for (int i = 0; i < 4; i++) {
                STUB.failNext("GET /v3/customers", 401);
            }
            jdbc.sql("DELETE FROM asaas_customer").update();
            requestPayment(UUID.randomUUID(), "50.00", inMinutes(15), UUID.randomUUID());
            var dead = awaitDlq();
            publisher.publishPending();

            var texts = new ArrayList<String>();
            for (var table : new String[] {"payment", "asaas_customer", "webhook_event", "outbox", "processed_events"}) {
                texts.add(String.join("\n", jdbc.sql("SELECT t::text FROM " + table + " t").query(String.class).list()));
            }
            for (var m = rabbit.receive(inspection, 2000); m != null; m = rabbit.receive(inspection, 500)) {
                texts.add(new String(m.getBody()) + m.getMessageProperties().getHeaders());
            }
            texts.add(new String(dead.getBody()) + dead.getMessageProperties().getHeaders());
            texts.add(out.getAll());

            for (var text : texts) {
                assertThat(text).doesNotContain(PERSONAL).doesNotContain(API_KEY, WEBHOOK_TOKEN, PAYMENTS_CLIENT_SECRET,
                        BROKER_PASSWORD);
            }
        } finally {
            admin.deleteQueue(inspection);
        }
    }
}
