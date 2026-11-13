package eventhub.payments.payment;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import eventhub.payments.asaas.AsaasClient;

/**
 * Consumo de `registration.cancelled.v1` (R8, FR-025, FR-026), com a linha do pagamento bloqueada: uma criação em
 * andamento termina antes, e a cobrança recém-criada é removida. Nenhum evento é publicado; aprovado não é estornado.
 */
@Component
public class PaymentCancellation {

    private static final Logger log = LoggerFactory.getLogger(PaymentCancellation.class);

    private final PaymentRepository payments;
    private final AsaasClient asaas;

    PaymentCancellation(PaymentRepository payments, AsaasClient asaas) {
        this.payments = payments;
        this.asaas = asaas;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void handle(UUID registrationId, UUID participantId, UUID correlationId) {
        if (payments.insertCancelledIfAbsent(registrationId, participantId, correlationId)) {
            log.info("Pagamento cancelado antes do pedido de cobrança: nenhuma cobrança será criada");
            return;
        }
        var payment = payments.lockByRegistration(registrationId);
        switch (payment.status()) {
            case PENDING_CREATION -> {
                payments.markCancelled(payment.id(), false);
                log.info("Pagamento cancelado antes da cobrança: paymentId={}", payment.id());
            }
            case CHARGE_CREATED -> {
                asaas.deletePayment(payment.asaasPaymentId());
                payments.markCancelled(payment.id(), true);
                log.info("Pagamento cancelado e cobrança removida: paymentId={}", payment.id());
            }
            default -> log.info("Cancelamento sem efeito no pagamento: status={}", payment.status());
        }
    }
}
