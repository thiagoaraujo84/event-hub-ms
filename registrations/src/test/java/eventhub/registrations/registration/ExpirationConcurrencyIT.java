package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/**
 * FR-003: execuções sobrepostas do job e o cancelamento simultâneo da mesma inscrição; exatamente uma transição vence e
 * a vaga é liberada uma vez. A aprovação não disputa com o job: os dois decidem pelo mesmo prazo, e quem pega a
 * inscrição bloqueada primeiro deixa a outra fora de PENDING_PAYMENT (PaymentResults e ExpirationJob relêem o estado).
 */
class ExpirationConcurrencyIT extends IntegrationTestBase {

    @Autowired
    private ExpirationJob job;

    private UUID pendingPayment(String token, UUID activity) {
        var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.json().get("status").asString()).isEqualTo("PENDING_PAYMENT");
        return UUID.fromString(res.json().get("id").asString());
    }

    private long events(String type, UUID id) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE type = ? AND aggregate_id = ?").params(type, id.toString())
                .query(Long.class).single();
    }

    @Test
    void overlappingRunsExpireEachRegistrationOnce() throws Exception {
        var activity = replicateActivity(10, "50.00");
        var ids = new ArrayList<UUID>();
        for (int i = 0; i < 10; i++) {
            ids.add(pendingPayment(Participants.token(i), activity));
        }
        clock.set(Instant.now().plus(16, ChronoUnit.MINUTES));

        try (var pool = Executors.newFixedThreadPool(3)) {
            var start = new CountDownLatch(1);
            var runs = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 3; i++) {
                runs.add(pool.submit(() -> {
                    start.await();
                    return job.expireDue();
                }));
            }
            start.countDown();
            var total = 0;
            for (var run : runs) {
                total += run.get();
            }
            assertThat(total).isEqualTo(10);
        }

        assertThat(reserved(activity)).isZero();
        for (var id : ids) {
            assertThat(events("registration.expired.v1", id)).isEqualTo(1);
        }
    }

    @Test
    void expiryAndCancellationOfTheSameRegistrationLeaveOneOutcome() throws Exception {
        var activity = replicateActivity(50, "50.00");
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 15; i++) {
                clock.reset();
                var token = Participants.token(i);
                var id = pendingPayment(token, activity);
                clock.set(Instant.now().plus(16, ChronoUnit.MINUTES));
                var start = new CountDownLatch(1);
                var cancel = pool.submit(() -> {
                    start.await();
                    return call("POST", "/api/registrations/" + id + "/cancel", token, null).status();
                });
                var expire = pool.submit(() -> {
                    start.await();
                    return job.expire(id);
                });
                start.countDown();
                var cancelStatus = cancel.get();
                var expired = expire.get();

                var status = jdbc.sql("SELECT status FROM registration WHERE id = ?").param(id).query(String.class)
                        .single();
                if (expired) {
                    // o cancelamento que chega depois encontra um estado terminal: 409 (FR-023)
                    assertThat(cancelStatus).isEqualTo(409);
                    assertThat(status).isEqualTo("EXPIRED");
                    assertThat(events("registration.cancelled.v1", id)).isZero();
                    assertThat(events("registration.expired.v1", id)).isEqualTo(1);
                } else {
                    assertThat(cancelStatus).isEqualTo(200);
                    assertThat(status).isEqualTo("CANCELLED");
                    assertThat(events("registration.expired.v1", id)).isZero();
                    assertThat(events("registration.cancelled.v1", id)).isEqualTo(1);
                }
                assertThat(reserved(activity)).isZero();
            }
        }
    }
}
