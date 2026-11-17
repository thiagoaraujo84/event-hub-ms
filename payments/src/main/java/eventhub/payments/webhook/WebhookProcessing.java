package eventhub.payments.webhook;

import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import eventhub.common.outbox.OutboxWriter;
import eventhub.payments.asaas.AsaasClient;
import eventhub.payments.payment.PaymentRepository;
import eventhub.payments.payment.PaymentStatus;

/**
 * Um evento do webhook, numa transação (R9; R4 da S5): deduplica pelo `id` do evento e, sempre depois de consultar a
 * cobrança no provedor (o corpo do webhook nunca basta):
 * <ul>
 * <li>aprovação (estado e valor conferidos, FR-023) leva CHARGE_CREATED a APPROVED e grava `payment.approved.v1`; de
 * CANCELLED, REJECTED ou EXPIRED é a aprovação tardia, registrada para tratamento manual;</li>
 * <li>vencimento e recusa, se a cobrança não está paga, removem a cobrança e levam CHARGE_CREATED a EXPIRED ou REJECTED,
 * gravando `payment.rejected.v1`;</li>
 * <li>remoção da cobrança não tem efeito; os demais tipos são ignorados.</li>
 * </ul>
 * Os eventos levam o `correlationId` do pedido original. Falha do provedor ou do banco desfaz tudo, inclusive o
 * registro do evento, para o provedor reenviar.
 */
@Component
class WebhookProcessing {

    enum Result { APPROVED, REJECTED, EXPIRED, IGNORED, UNKNOWN_CHARGE, NO_EFFECT, NOT_CONFIRMED, NOT_APPLIED, REPEATED }

    private record Failure(PaymentStatus status, String reason) {
    }

    static final Set<String> APPROVAL_EVENTS = Set.of("PAYMENT_CONFIRMED", "PAYMENT_RECEIVED");
    private static final Map<String, Failure> FAILURE_EVENTS = Map.of(
            "PAYMENT_OVERDUE", new Failure(PaymentStatus.EXPIRED, "EXPIRED"),
            "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED", new Failure(PaymentStatus.REJECTED, "REFUSED"));
    /** Tipos que exigem o identificador da cobrança no corpo. */
    static final Set<String> CHARGE_EVENTS = Set.of("PAYMENT_CONFIRMED", "PAYMENT_RECEIVED", "PAYMENT_OVERDUE",
            "PAYMENT_CREDIT_CARD_CAPTURE_REFUSED");
    private static final String DELETED_EVENT = "PAYMENT_DELETED";
    private static final Set<PaymentStatus> APPROVABLE = Set.of(PaymentStatus.CHARGE_CREATED, PaymentStatus.CANCELLED,
            PaymentStatus.REJECTED, PaymentStatus.EXPIRED);
    private static final Set<String> PAID = Set.of("CONFIRMED", "RECEIVED");
    private static final Logger log = LoggerFactory.getLogger(WebhookProcessing.class);

    private final JdbcClient jdbc;
    private final PaymentRepository payments;
    private final AsaasClient asaas;
    private final OutboxWriter outbox;

    WebhookProcessing(JdbcClient jdbc, PaymentRepository payments, AsaasClient asaas, OutboxWriter outbox) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.asaas = asaas;
        this.outbox = outbox;
    }

    @Transactional
    public Result handle(String eventId, String eventType, String asaasPaymentId) {
        // o resultado provisório é trocado pelo final antes do commit; um evento repetido espera o primeiro e não entra
        var inserted = jdbc.sql("""
                INSERT INTO webhook_event (event_id, event_type, result) VALUES (:id, :type, 'IGNORED')
                ON CONFLICT (event_id) DO NOTHING
                """).param("id", eventId).param("type", eventType).update() == 1;
        if (!inserted) {
            log.info("Evento do webhook repetido, sem efeito: type={}", eventType);
            return Result.REPEATED;
        }
        var result = process(eventType, asaasPaymentId);
        jdbc.sql("UPDATE webhook_event SET result = :result WHERE event_id = :id")
                .param("result", result.name()).param("id", eventId).update();
        return result;
    }

    private Result process(String eventType, String asaasPaymentId) {
        if (DELETED_EVENT.equals(eventType)) {
            deleted(asaasPaymentId);
            return Result.IGNORED;
        }
        var failure = FAILURE_EVENTS.get(eventType);
        if (!APPROVAL_EVENTS.contains(eventType) && failure == null) {
            log.info("Evento do webhook ignorado: type={}", eventType);
            return Result.IGNORED;
        }
        var found = payments.lockByAsaasPaymentId(asaasPaymentId);
        if (found.isEmpty()) {
            log.warn("webhook_unknown_charge: evento de cobrança desconhecida, sem efeito type={}", eventType);
            return Result.UNKNOWN_CHARGE;
        }
        var payment = found.get();
        var callerCorrelation = MDC.get("correlationId");
        MDC.put("correlationId", payment.correlationId().toString());
        MDC.put("registrationId", payment.registrationId().toString());
        try {
            return failure == null ? approve(payment, asaasPaymentId) : fail(payment, asaasPaymentId, failure);
        } finally {
            MDC.remove("registrationId");
            if (callerCorrelation == null) {
                MDC.remove("correlationId");
            } else {
                MDC.put("correlationId", callerCorrelation);
            }
        }
    }

    /** FR-008 da S5: remoção da cobrança no provedor nunca tem efeito; fora de CANCELLED, registra que foi por fora. */
    private void deleted(String asaasPaymentId) {
        if (asaasPaymentId == null) {
            log.info("Remoção de cobrança sem identificador, sem efeito");
            return;
        }
        payments.lockByAsaasPaymentId(asaasPaymentId)
                .filter(p -> p.status() != PaymentStatus.CANCELLED)
                .ifPresent(p -> log.warn("charge_deleted_externally: cobrança removida fora do sistema, sem efeito "
                        + "registrationId={} status={}", p.registrationId(), p.status()));
    }

    /** FR-007 e FR-009 da S5: só aplica com a cobrança não paga no provedor, e a remove na mesma transação. */
    private Result fail(PaymentRepository.Payment payment, String asaasPaymentId, Failure failure) {
        if (payment.status() != PaymentStatus.CHARGE_CREATED) {
            log.info("Vencimento ou recusa sem efeito: status={}", payment.status());
            return Result.NO_EFFECT;
        }
        var charge = asaas.getPayment(asaasPaymentId);
        var providerStatus = charge.map(AsaasClient.Charge::status).orElse("NOT_FOUND");
        if (charge.isEmpty() || PAID.contains(providerStatus)) {
            log.warn("webhook_not_applied: vencimento ou recusa não aplicado registrationId={} status={}",
                    payment.registrationId(), providerStatus);
            return Result.NOT_APPLIED;
        }
        asaas.deletePayment(asaasPaymentId);
        var version = payments.markRejected(payment.id(), failure.status(), failure.reason(), true);
        var event = new LinkedHashMap<String, Object>();
        event.put("registrationId", payment.registrationId().toString());
        event.put("paymentId", payment.id().toString());
        event.put("reason", failure.reason());
        outbox.write("payment.rejected.v1", payment.id().toString(), version, event);
        log.info("Pagamento sem aprovação: status={} reason={} paymentId={}, cobrança removida", failure.status(),
                failure.reason(), payment.id());
        return failure.status() == PaymentStatus.EXPIRED ? Result.EXPIRED : Result.REJECTED;
    }

    /** Aprovação normal (CHARGE_CREATED) ou tardia (CANCELLED, REJECTED, EXPIRED; FR-010 da S5), sempre conferida. */
    private Result approve(PaymentRepository.Payment payment, String asaasPaymentId) {
        if (!APPROVABLE.contains(payment.status())) {
            log.info("Aprovação sem efeito: status={}", payment.status());
            return Result.NO_EFFECT;
        }
        var charge = asaas.getPayment(asaasPaymentId);
        var confirmed = charge.isPresent() && PAID.contains(charge.get().status()) && charge.get().value() != null
                && charge.get().value().compareTo(payment.amount()) == 0;
        if (!confirmed) {
            log.warn("webhook_not_confirmed: o provedor não confirma a cobrança registrationId={} status={} value={}",
                    payment.registrationId(), charge.map(AsaasClient.Charge::status).orElse("NOT_FOUND"),
                    charge.map(AsaasClient.Charge::value).orElse(null));
            return Result.NOT_CONFIRMED;
        }
        if (payment.status() != PaymentStatus.CHARGE_CREATED) {
            log.warn("late_payment_recorded: aprovação tardia, para tratamento manual registrationId={} paymentId={} status={}",
                    payment.registrationId(), payment.id(), payment.status());
        }
        var version = payments.markApproved(payment.id());
        var event = new LinkedHashMap<String, Object>();
        event.put("registrationId", payment.registrationId().toString());
        event.put("paymentId", payment.id().toString());
        event.put("amount", payment.amount().setScale(2, RoundingMode.UNNECESSARY).toPlainString());
        outbox.write("payment.approved.v1", payment.id().toString(), version, event);
        log.info("Pagamento aprovado: paymentId={}", payment.id());
        return Result.APPROVED;
    }
}
