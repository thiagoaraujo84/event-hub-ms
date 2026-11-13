package eventhub.payments.payment;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import eventhub.payments.asaas.AsaasClient;

/**
 * Consumo de `payment.requested.v1` (R7): registra o pagamento, bloqueia a linha e cria a cobrança no provedor na mesma
 * transação. Repetir é seguro: um pagamento por inscrição, e a cobrança é procurada pela referência externa antes de
 * ser criada. Qualquer falha desfaz tudo e a mensagem vai ao retry (FR-019); o destino final da falha que não pode dar
 * certo é FAILED (`ChargeFailure`, S5).
 * ponytail: bloqueio da linha durante a chamada ao provedor; trocar por estado de remoção pendente se o provedor lento
 * travar webhook e cancelamento.
 */
@Component
public class ChargeCreation {

    private static final Logger log = LoggerFactory.getLogger(ChargeCreation.class);
    private static final ZoneId SAO_PAULO = ZoneId.of("America/Sao_Paulo");

    private final PaymentRepository payments;
    private final AsaasCustomers customers;
    private final AsaasClient asaas;
    private final Clock clock;

    ChargeCreation(PaymentRepository payments, AsaasCustomers customers, AsaasClient asaas, Clock clock) {
        this.payments = payments;
        this.customers = customers;
        this.asaas = asaas;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void handle(UUID registrationId, UUID participantId, BigDecimal amount, Instant expiresAt, UUID correlationId) {
        payments.insertPendingIfAbsent(registrationId, participantId, amount, expiresAt, correlationId);
        var payment = payments.lockByRegistration(registrationId);
        if (payment.status() != PaymentStatus.PENDING_CREATION) {
            log.info("Pedido de cobrança sem efeito: status={}", payment.status());
            return;
        }
        if (!clock.instant().isBefore(payment.expiresAt())) {
            // nunca cobrança pagável depois do prazo nem vencimento no passado; a S5 expira a inscrição
            log.warn("charge_skipped_expired: pedido de cobrança depois do prazo, nada criado registrationId={}",
                    registrationId);
            return;
        }
        var customer = customers.ensure(payment.participantId());
        var dueDate = payment.expiresAt().atZone(SAO_PAULO).toLocalDate();
        var charge = asaas.findPayment(registrationId.toString())
                .orElseGet(() -> asaas.createPayment(customer, payment.amount(), dueDate, registrationId));
        payments.markChargeCreated(payment.id(), charge.id(), charge.invoiceUrl());
        log.info("Cobrança criada: paymentId={} dueDate={}", payment.id(), dueDate);
    }
}
