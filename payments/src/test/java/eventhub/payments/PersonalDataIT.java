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
 * T21 e T26: depois do fluxo completo (cobrança, falha com retry e DLQ, webhook, cancelamento), nome, CPF, endereço e
 * e-mail do participante de seed não estão no banco de Pagamentos, nos logs nem nas mensagens; os segredos também não.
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
            // um pedido que falha até a DLQ: nem a mensagem de erro do provedor nem os cabeçalhos levam dados
            for (int i = 0; i < 4; i++) {
                STUB.failNext("POST /v3/payments", 500);
            }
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
