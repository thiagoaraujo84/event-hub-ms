package eventhub.registrations.registration;

import java.time.Clock;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import eventhub.common.outbox.OutboxWriter;
import eventhub.registrations.waitlist.WaitlistPromotion;

/**
 * Expiração das reservas pagas vencidas (RN02, research R1 da S5): PENDING_PAYMENT com o prazo vencido vai a EXPIRED,
 * libera a vaga, grava `registration.expired.v1` e promove a fila, numa transação por inscrição, com a ordem de
 * bloqueios do cancelamento (atividade, depois inscrição). A releitura sob bloqueio torna seguras as execuções
 * sobrepostas e a disputa com aprovação, recusa e cancelamento: quem chega depois encontra outro estado.
 * ponytail: sem trava distribuída; execuções sobrepostas fazem trabalho em dobro, ShedLock se houver várias instâncias.
 */
@Component
public class ExpirationJob {

    private static final Logger log = LoggerFactory.getLogger(ExpirationJob.class);

    private final RegistrationRepository repository;
    private final OutboxWriter outbox;
    private final WaitlistPromotion promotion;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int batch;

    ExpirationJob(RegistrationRepository repository, OutboxWriter outbox, WaitlistPromotion promotion,
                  TransactionTemplate tx, Clock clock, @Value("${eventhub.registration.expiration-batch:100}") int batch) {
        this.repository = repository;
        this.outbox = outbox;
        this.promotion = promotion;
        this.tx = tx;
        this.clock = clock;
        this.batch = batch;
    }

    /**
     * Expira as vencidas, em lotes; devolve quantas expiraram. Uma falha numa inscrição não para as demais, e as que
     * falharam saem das buscas seguintes da execução, para não ocupar o lote.
     */
    @Scheduled(initialDelayString = "${eventhub.registration.expiration-interval:10s}",
            fixedDelayString = "${eventhub.registration.expiration-interval:10s}")
    public int expireDue() {
        var expired = 0;
        var failed = new HashSet<UUID>();
        List<UUID> due;
        do {
            due = repository.findExpired(clock.instant(), batch, failed);
            for (var id : due) {
                try {
                    if (expire(id)) {
                        expired++;
                    }
                } catch (RuntimeException e) {
                    failed.add(id);
                    log.error("expiration_failed: expiração falhou, tenta de novo na próxima execução registrationId={} causa={}",
                            id, e.getClass().getName());
                }
            }
        } while (due.size() == batch);
        return expired;
    }

    /** Expira uma inscrição, se ainda estiver PENDING_PAYMENT com o prazo vencido; numa transação própria. */
    boolean expire(UUID id) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            var activityId = repository.activityOf(id).orElse(null);
            if (activityId == null) {
                return false;
            }
            repository.lockActivity(activityId);
            var current = repository.lockForSettling(id);
            if (current.status() != RegistrationStatus.PENDING_PAYMENT
                    || current.expiresAt().isAfter(clock.instant())) {
                return false;
            }
            MDC.put("correlationId", current.correlationId().toString());
            MDC.put("registrationId", id.toString());
            try {
                var version = repository.markStatus(id, RegistrationStatus.EXPIRED);
                repository.releaseSeat(activityId);
                var payload = new LinkedHashMap<String, Object>();
                payload.put("registrationId", id.toString());
                payload.put("activityId", activityId.toString());
                payload.put("participantId", current.participantId().toString());
                // a expiração é a causa: o evento dela vem antes dos da promoção na outbox
                outbox.write("registration.expired.v1", id.toString(), version, payload);
                log.info("Inscrição expirada: prazo vencido sem pagamento activityId={} expiresAt={}", activityId,
                        current.expiresAt());
                promotion.promote(activityId);
                return true;
            } finally {
                MDC.remove("correlationId");
                MDC.remove("registrationId");
            }
        }));
    }
}
