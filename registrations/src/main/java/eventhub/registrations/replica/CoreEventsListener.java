package eventhub.registrations.replica;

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
import eventhub.registrations.registration.PaymentResults;
import eventhub.registrations.replica.ActivityReplica.ActivityState;

/**
 * Consome a fila de entrada de Inscrições (`registrations.core`): os eventos do Núcleo, que atualizam as réplicas, e
 * `payment.approved.v1` de Pagamentos, que confirma a inscrição paga (R5). Cada mensagem roda em uma transação
 * com a deduplicação por `messageId`; qualquer falha (payload inválido, violação de CHECK) desfaz tudo e entra no
 * retry com DLQ (FR-016a). Campos desconhecidos são ignorados.
 */
@Component
class CoreEventsListener {

    private static final Logger log = LoggerFactory.getLogger(CoreEventsListener.class);

    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final ProcessedEvents processed;
    private final ActivityReplica activities;
    private final MemberReplica members;
    private final ConsumerRetry retry;
    private final PaymentResults payments;

    CoreEventsListener(JsonMapper json, TransactionTemplate tx, ProcessedEvents processed, ActivityReplica activities,
                       MemberReplica members, ConsumerRetry retry, PaymentResults payments) {
        this.json = json;
        this.tx = tx;
        this.processed = processed;
        this.activities = activities;
        this.members = members;
        this.retry = retry;
        this.payments = payments;
    }

    @RabbitListener(queues = "${eventhub.consumer.queue}")
    void onMessage(Message message) {
        try {
            var envelope = json.readTree(message.getBody());
            MDC.put("correlationId", UUID.fromString(text(envelope, "correlationId")).toString());
            tx.executeWithoutResult(status -> handle(envelope));
        } catch (Exception e) {
            retry.fail(message, e);
        } finally {
            MDC.remove("correlationId");
            MDC.remove("registrationId");
        }
    }

    private void handle(JsonNode envelope) {
        var type = text(envelope, "type");
        var messageId = UUID.fromString(text(envelope, "messageId"));
        var version = longField(envelope, "aggregateVersion");
        if (!processed.markProcessed(messageId)) {
            log.info("Mensagem repetida ignorada: type={} messageId={}", type, messageId);
            return;
        }
        var payload = envelope.required("payload");
        switch (type) {
            case "activity.published.v1", "activity.updated.v1" -> activities.apply(activity(payload), version);
            case "organization.member-added.v1" -> members.apply(uuid(payload, "organizationId"),
                    uuid(payload, "userId"), false, version);
            case "organization.member-removed.v1" -> members.apply(uuid(payload, "organizationId"),
                    uuid(payload, "userId"), true, version);
            case "payment.approved.v1" -> {
                var registrationId = uuid(payload, "registrationId");
                MDC.put("registrationId", registrationId.toString());
                payments.approve(registrationId, uuid(payload, "paymentId"));
            }
            case "payment.rejected.v1" -> {
                var registrationId = uuid(payload, "registrationId");
                MDC.put("registrationId", registrationId.toString());
                payments.reject(registrationId, uuid(payload, "paymentId"));
            }
            default -> {
                log.info("Tipo de evento ignorado: type={} messageId={}", type, messageId);
                return;
            }
        }
        log.info("Evento consumido: type={} messageId={} aggregateVersion={}", type, messageId, version);
    }

    private static ActivityState activity(JsonNode p) {
        return new ActivityState(uuid(p, "activityId"), uuid(p, "eventId"), uuid(p, "organizationId"),
                Math.toIntExact(longField(p, "capacity")), new BigDecimal(text(p, "price")),
                Instant.parse(text(p, "startsAt")), Instant.parse(text(p, "endsAt")),
                Instant.parse(text(p, "registrationOpensAt")), Instant.parse(text(p, "registrationClosesAt")),
                bool(p, "waitlistEnabled"));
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

    private static long longField(JsonNode node, String field) {
        var value = node.required(field);
        if (!value.isIntegralNumber()) {
            throw new IllegalArgumentException("campo não inteiro: " + field);
        }
        return value.asLong();
    }

    private static boolean bool(JsonNode node, String field) {
        var value = node.required(field);
        if (!value.isBoolean()) {
            throw new IllegalArgumentException("campo não booleano: " + field);
        }
        return value.asBoolean();
    }
}
