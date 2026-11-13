package eventhub.payments.webhook;

import java.math.RoundingMode;
import java.util.LinkedHashMap;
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
 * Um evento do webhook, numa transação (R9): deduplica pelo `id` do evento, ignora os tipos que não são da S4 e, para
 * um pagamento CHARGE_CREATED, só aprova depois de consultar a cobrança no provedor (estado e valor; o corpo do webhook
 * nunca basta, FR-023). A aprovação grava `payment.approved.v1` na outbox com o `correlationId` do pedido original.
 * Falha do provedor ou do banco desfaz tudo, inclusive o registro do evento, para o provedor reenviar.
 */
@Component
class WebhookProcessing {

    enum Result { APPROVED, IGNORED, UNKNOWN_CHARGE, NO_EFFECT, NOT_CONFIRMED, REPEATED }

    static final Set<String> APPROVAL_EVENTS = Set.of("PAYMENT_CONFIRMED", "PAYMENT_RECEIVED");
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
        if (!APPROVAL_EVENTS.contains(eventType)) {
            log.info("Evento do webhook ignorado: type={}", eventType);
            return Result.IGNORED;
        }
        var found = payments.lockByAsaasPaymentId(asaasPaymentId);
        if (found.isEmpty()) {
            log.warn("webhook_unknown_charge: aprovação de cobrança desconhecida, sem efeito type={}", eventType);
            return Result.UNKNOWN_CHARGE;
        }
        var payment = found.get();
        var callerCorrelation = MDC.get("correlationId");
        MDC.put("correlationId", payment.correlationId().toString());
        MDC.put("registrationId", payment.registrationId().toString());
        try {
            if (payment.status() != PaymentStatus.CHARGE_CREATED) {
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
            var version = payments.markApproved(payment.id());
            var event = new LinkedHashMap<String, Object>();
            event.put("registrationId", payment.registrationId().toString());
            event.put("paymentId", payment.id().toString());
            event.put("amount", payment.amount().setScale(2, RoundingMode.UNNECESSARY).toPlainString());
            outbox.write("payment.approved.v1", payment.id().toString(), version, event);
            log.info("Pagamento aprovado: paymentId={}", payment.id());
            return Result.APPROVED;
        } finally {
            MDC.remove("registrationId");
            if (callerCorrelation == null) {
                MDC.remove("correlationId");
            } else {
                MDC.put("correlationId", callerCorrelation);
            }
        }
    }
}
