package eventhub.payments.payment;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import eventhub.payments.asaas.AsaasClient;
import eventhub.payments.asaas.AsaasException;

/**
 * Consumo de `registration.cancelled.v1` e `registration.expired.v1` (R8, FR-025, FR-026; R7 da S5), com a linha do
 * pagamento bloqueada: uma criação em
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
                if (!removeUnlessPaid(payment)) {
                    return;
                }
                payments.markCancelled(payment.id(), true);
                log.info("Pagamento cancelado e cobrança removida: paymentId={}", payment.id());
            }
            default -> log.info("Cancelamento sem efeito no pagamento: status={}", payment.status());
        }
    }

    /**
     * Remove a cobrança; se o provedor recusar porque ela já foi paga, deixa o pagamento como está e espera o webhook de
     * aprovação (clarificação de 2026-11-13 da S5), sem retry nem DLQ. Outra recusa ou falha sobe para o retry.
     */
    private boolean removeUnlessPaid(PaymentRepository.Payment payment) {
        try {
            asaas.deletePayment(payment.asaasPaymentId());
            return true;
        } catch (AsaasException e) {
            if (e.status() < 400 || e.status() >= 500) {
                throw e;
            }
            var paid = asaas.getPayment(payment.asaasPaymentId())
                    .map(c -> "CONFIRMED".equals(c.status()) || "RECEIVED".equals(c.status())).orElse(false);
            if (!paid) {
                throw e;
            }
            log.warn("charge_already_paid: remoção recusada, cobrança já paga; aguarda a aprovação registrationId={}",
                    payment.registrationId());
            return false;
        }
    }
}
