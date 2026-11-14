package eventhub.payments.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import eventhub.common.messaging.ProcessedEvents;
import eventhub.common.outbox.OutboxWriter;
import eventhub.payments.asaas.AsaasException;

/**
 * Destino final da criação da cobrança que não pode dar certo (R6 da S5): FAILED com o motivo e `payment.rejected.v1`,
 * numa transação nova, depois de desfeita a da tentativa. Marca a mensagem como processada, para ela não ir à DLQ.
 * Só um pagamento ainda PENDING_CREATION falha; cancelado no meio, nada muda (FR-015).
 */
@Component
public class ChargeFailure {

    private static final Logger log = LoggerFactory.getLogger(ChargeFailure.class);

    private final PaymentRepository payments;
    private final ProcessedEvents processed;
    private final OutboxWriter outbox;

    ChargeFailure(PaymentRepository payments, ProcessedEvents processed, OutboxWriter outbox) {
        this.payments = payments;
        this.processed = processed;
        this.outbox = outbox;
    }

    /**
     * Indisponibilidade do Asaas ou do Keycloak, que vale nova tentativa: conexão, tempo esgotado, 5xx ou 429. O
     * endpoint de token do Keycloak chega aqui como a causa de uma `OAuth2AuthorizationException`.
     */
    public static boolean unavailable(Throwable failure) {
        for (var t = failure; t != null; t = t.getCause()) {
            if (t instanceof ProviderUnavailableException || t instanceof ResourceAccessException
                    || t instanceof HttpServerErrorException || t instanceof HttpClientErrorException.TooManyRequests) {
                return true;
            }
            if (t instanceof AsaasException e && (e.status() >= 500 || e.status() == 429)) {
                return true;
            }
        }
        return false;
    }

    @Transactional
    public void fail(UUID messageId, UUID registrationId, UUID participantId, BigDecimal amount, Instant expiresAt,
                     UUID correlationId, String reason) {
        if (!processed.markProcessed(messageId)) {
            return;
        }
        payments.insertPendingIfAbsent(registrationId, participantId, amount, expiresAt, correlationId);
        var payment = payments.lockByRegistration(registrationId);
        if (payment.status() != PaymentStatus.PENDING_CREATION) {
            log.info("Falha na criação da cobrança sem efeito: status={} reason={}", payment.status(), reason);
            return;
        }
        var version = payments.markRejected(payment.id(), PaymentStatus.FAILED, reason, false);
        var event = new LinkedHashMap<String, Object>();
        event.put("registrationId", registrationId.toString());
        event.put("paymentId", payment.id().toString());
        event.put("reason", reason);
        outbox.write("payment.rejected.v1", payment.id().toString(), version, event);
        log.info("Pagamento falhou: reason={} paymentId={}", reason, payment.id());
    }
}
