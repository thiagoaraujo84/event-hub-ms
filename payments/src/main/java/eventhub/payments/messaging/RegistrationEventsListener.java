package eventhub.payments.messaging;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import eventhub.common.messaging.ConsumerRetry;
import eventhub.common.messaging.ProcessedEvents;
import eventhub.payments.payment.ChargeCreation;
import eventhub.payments.payment.ChargeFailure;
import eventhub.payments.payment.PaymentCancellation;
import eventhub.payments.payment.ProfileIncompleteException;

/**
 * Consome os eventos de Inscrições (`payments.registrations`): `payment.requested.v1`, `registration.cancelled.v1` e
 * `registration.expired.v1` (este com o mesmo efeito do cancelamento, research R7 da S5).
 * Cada mensagem roda numa transação com a deduplicação por `messageId`; qualquer falha desfaz tudo e entra no retry
 * com DLQ, exceto a criação da cobrança que não pode dar certo, que termina em FAILED (`ChargeFailure`, S5). Campos desconhecidos são ignorados; tipo desconhecido é confirmado sem efeito.
 * ponytail: consumidor único serializa a criação de clientes do mesmo participante; bloqueio consultivo por
 * participante se a concorrência subir.
 */
@Component
class RegistrationEventsListener {

    private static final Logger log = LoggerFactory.getLogger(RegistrationEventsListener.class);

    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final ProcessedEvents processed;
    private final ChargeCreation charges;
    private final PaymentCancellation cancellations;
    private final ChargeFailure failures;
    private final ConsumerRetry retry;

    RegistrationEventsListener(JsonMapper json, TransactionTemplate tx, ProcessedEvents processed,
                               ChargeCreation charges, PaymentCancellation cancellations, ChargeFailure failures,
                               ConsumerRetry retry) {
        this.json = json;
        this.tx = tx;
        this.processed = processed;
        this.charges = charges;
        this.cancellations = cancellations;
        this.failures = failures;
        this.retry = retry;
    }

    @RabbitListener(queues = "${eventhub.consumer.queue}")
    void onMessage(Message message) {
        JsonNode envelope = null;
        try {
            envelope = json.readTree(message.getBody());
            MDC.put("correlationId", UUID.fromString(text(envelope, "correlationId")).toString());
            var parsed = envelope;
            tx.executeWithoutResult(status -> handle(parsed));
        } catch (Exception e) {
            if (!failCharge(envelope, message, e)) {
                retry.fail(message, e);
            }
        } finally {
            MDC.remove("correlationId");
            MDC.remove("registrationId");
        }
    }

    /**
     * Destino final da criação da cobrança (R6 da S5): cadastro incompleto falha já; indisponibilidade falha só na última
     * tentativa. Devolve false para seguir o retry (e a DLQ), inclusive se o próprio registro da falha der errado.
     */
    private boolean failCharge(JsonNode envelope, Message message, Exception e) {
        if (envelope == null || !"payment.requested.v1".equals(envelope.path("type").asString(null))) {
            return false;
        }
        String reason;
        if (e instanceof ProfileIncompleteException) {
            reason = "PROFILE_INCOMPLETE";
        } else if (ChargeFailure.unavailable(e) && retry.lastAttempt(message)) {
            reason = "PROVIDER_UNAVAILABLE";
        } else {
            return false;
        }
        try {
            var payload = envelope.required("payload");
            MDC.put("registrationId", text(payload, "registrationId"));
            failures.fail(UUID.fromString(text(envelope, "messageId")), uuid(payload, "registrationId"),
                    uuid(payload, "participantId"), new BigDecimal(text(payload, "amount")),
                    Instant.parse(text(payload, "expiresAt")), UUID.fromString(text(envelope, "correlationId")), reason);
            return true;
        } catch (RuntimeException failure) {
            log.error("Falha ao registrar a falha da cobrança: reason={} causa={}", reason, failure.getClass().getName());
            return false;
        }
    }

    private void handle(JsonNode envelope) {
        var type = text(envelope, "type");
        var messageId = UUID.fromString(text(envelope, "messageId"));
        if (!processed.markProcessed(messageId)) {
            log.info("Mensagem repetida ignorada: type={} messageId={}", type, messageId);
            return;
        }
        var payload = envelope.required("payload");
        var correlationId = UUID.fromString(text(envelope, "correlationId"));
        var registrationId = uuid(payload, "registrationId");
        MDC.put("registrationId", registrationId.toString());
        switch (type) {
            case "payment.requested.v1" -> charges.handle(registrationId, uuid(payload, "participantId"),
                    new BigDecimal(text(payload, "amount")), Instant.parse(text(payload, "expiresAt")), correlationId);
            case "registration.cancelled.v1", "registration.expired.v1" -> cancellations.handle(registrationId, uuid(payload, "participantId"),
                    correlationId);
            default -> {
                log.info("Tipo de evento ignorado: type={} messageId={}", type, messageId);
                return;
            }
        }
        log.info("Evento consumido: type={} messageId={}", type, messageId);
    }

    private static String text(JsonNode node, String field) {
        var value = node.required(field);
        if (!value.isString()) {
            throw new IllegalArgumentException("campo não textual: " + field);
        }
        return value.asString();
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(text(node, field));
    }
}
