package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

import eventhub.payments.support.IntegrationTestBase;

/** FR-026, SC-006: o cancelamento que chega durante a criação espera o bloqueio e remove a cobrança recém-criada. */
class CancelDuringCreationIT extends IntegrationTestBase {

    @Test
    void aCancellationDuringASlowCreationRemovesTheNewCharge() {
        var registration = UUID.randomUUID();
        STUB.delayNext("POST /v3/payments", Duration.ofMillis(1500));
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());
        // a criação está em andamento: o pagamento existe (bloqueado) e o provedor ainda não respondeu
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> STUB.requests("POST /v3/payments") == 1);

        cancelRegistration(registration, PARTICIPANT, UUID.randomUUID());

        var cancelled = awaitPaymentStatus(registration, "CANCELLED");
        assertThat(cancelled.asaasPaymentId()).as("a criação terminou antes do cancelamento ver a linha").isNotNull();
        var charge = STUB.state().path("payments").get(0);
        assertThat(charge.path("externalReference").asString()).isEqualTo(registration.toString());
        assertThat(charge.path("deleted").asBoolean()).as("nenhuma cobrança pagável depois do cancelamento").isTrue();
    }
}
