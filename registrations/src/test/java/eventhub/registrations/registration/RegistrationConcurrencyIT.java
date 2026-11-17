package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** T08: a ocupação nunca supera a capacidade, com participantes distintos disputando as mesmas vagas. */
class RegistrationConcurrencyIT extends IntegrationTestBase {

    @org.springframework.beans.factory.annotation.Autowired
    private ExpirationJob expirationJob;

    private int post(String token, UUID activityId) {
        return call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID()).status();
    }

    private List<Integer> race(UUID activityId, int from, int to) throws Exception {
        var tokens = new ArrayList<String>();
        for (int i = from; i < to; i++) {
            tokens.add(Participants.token(i));
        }
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(tokens.size());
        var futures = new ArrayList<Future<Integer>>();
        for (var token : tokens) {
            futures.add(pool.submit(() -> {
                start.await();
                return post(token, activityId);
            }));
        }
        start.countDown();
        var statuses = new ArrayList<Integer>();
        for (var f : futures) {
            statuses.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        return statuses;
    }

    private void assertInvariant(UUID activityId, int capacity, long confirmed) {
        var reserved = jdbc.sql("SELECT reserved FROM activity_capacity WHERE activity_id = ?").param(activityId)
                .query(Integer.class).single();
        var occupying = jdbc.sql("SELECT count(*) FROM registration WHERE activity_id = ? "
                + "AND status IN ('PENDING_PAYMENT', 'CONFIRMED')").param(activityId).query(Long.class).single();
        assertThat(reserved).isLessThanOrEqualTo(capacity);
        assertThat(reserved).isEqualTo(confirmed).isEqualTo(occupying.intValue());
        // um par de eventos por inscrição confirmada, nenhum por recusada
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'registration.created.v1'")
                .query(Long.class).single()).isEqualTo(confirmed);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'registration.confirmed.v1'")
                .query(Long.class).single()).isEqualTo(confirmed);
    }

    @Test
    void fortyConcurrentRequestsForTenSeatsConfirmExactlyTen() throws Exception {
        var activity = replicateActivity(10, "0.00");

        var statuses = race(activity, 0, 40);

        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(10L);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(30L);
        assertInvariant(activity, 10, 10);
    }

    @Test
    void twelveConcurrentRequestsForTenSeatsConfirmExactlyTen() throws Exception {
        var activity = replicateActivity(10, "0.00");

        var statuses = race(activity, 0, 12);

        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(10L);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(2L);
        assertInvariant(activity, 10, 10);
    }

    @Test
    void twoConcurrentRequestsForTheLastSeatConfirmOnlyOne() throws Exception {
        var activity = replicateActivity(5, "0.00");
        for (int i = 0; i < 4; i++) {
            assertThat(post(Participants.token(i), activity)).isEqualTo(201);
        }

        var statuses = race(activity, 4, 6);

        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        assertInvariant(activity, 5, 5);
    }

    /**
     * T08 estendido (SC-006, S5): inscrições, cancelamentos, aprovação, recusas e o job de expiração em paralelo na
     * mesma atividade paga com fila. A ocupação nunca passa da capacidade, coincide com PENDING_PAYMENT + CONFIRMED e,
     * com a janela aberta, fila não vazia não convive com vaga livre.
     */
    @Test
    void mixedPaidOutcomesKeepTheOccupancyCoherent() throws Exception {
        var capacity = 5;
        var activity = replicateActivity(capacity, "50.00", true);
        var ids = new ArrayList<UUID>();
        for (int i = 0; i < 10; i++) {
            var res = call("POST", "/api/registrations", Participants.token(i), "{\"activityId\":\"" + activity + "\"}",
                    "Idempotency-Key", "k-" + UUID.randomUUID());
            ids.add(UUID.fromString(res.json().get("id").asString()));
        }
        // as cinco primeiras ocupam (PENDING_PAYMENT, prazo vencido logo abaixo); as cinco seguintes estão na fila
        var messages = new ArrayList<UUID>();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(8);
        var futures = new ArrayList<Future<?>>();
        futures.add(pool.submit(() -> {
            start.await();
            return call("POST", "/api/registrations/" + ids.get(0) + "/cancel", Participants.token(0), null).status();
        }));
        futures.add(pool.submit(() -> {
            start.await();
            return call("POST", "/api/registrations/" + ids.get(6) + "/cancel", Participants.token(6), null).status();
        }));
        for (var rejected : List.of(ids.get(1), ids.get(2))) {
            futures.add(pool.submit(() -> {
                start.await();
                var payload = new java.util.LinkedHashMap<String, Object>();
                payload.put("registrationId", rejected.toString());
                payload.put("paymentId", UUID.randomUUID().toString());
                payload.put("reason", "REFUSED");
                synchronized (messages) {
                    messages.add(publishEvent("payments.events", "payment.rejected.v1", payload.get("paymentId").toString(),
                            3, payload, UUID.randomUUID()));
                }
                return null;
            }));
        }
        futures.add(pool.submit(() -> {
            start.await();
            var payload = new java.util.LinkedHashMap<String, Object>();
            payload.put("registrationId", ids.get(3).toString());
            payload.put("paymentId", UUID.randomUUID().toString());
            payload.put("amount", "50.00");
            synchronized (messages) {
                messages.add(publishEvent("payments.events", "payment.approved.v1", payload.get("paymentId").toString(), 3,
                        payload, UUID.randomUUID()));
            }
            return null;
        }));
        futures.add(pool.submit(() -> {
            start.await();
            clock.set(java.time.Instant.now().plus(16, java.time.temporal.ChronoUnit.MINUTES));
            return expirationJob.expireDue();
        }));
        start.countDown();
        for (var f : futures) {
            f.get(60, TimeUnit.SECONDS);
        }
        pool.shutdown();
        for (var message : messages) {
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> jdbc.sql(
                    "SELECT count(*) FROM processed_events WHERE message_id = ?").param(message).query(Long.class)
                    .single() == 1L);
        }

        var reserved = reserved(activity);
        var occupying = jdbc.sql("SELECT count(*) FROM registration WHERE activity_id = ? "
                + "AND status IN ('PENDING_PAYMENT', 'CONFIRMED')").param(activity).query(Long.class).single();
        assertThat(reserved).isLessThanOrEqualTo(capacity).isEqualTo(occupying.intValue());
        if (!queue(activity).isEmpty()) {
            assertThat(reserved).as("fila não vazia sem vaga livre, com a janela aberta").isEqualTo(capacity);
        }
        for (var id : ids) {
            var expiredOrCancelled = jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = ? AND type IN "
                    + "('registration.expired.v1', 'registration.cancelled.v1')").param(id.toString()).query(Long.class)
                    .single();
            assertThat(expiredOrCancelled).as("no máximo um desfecho por inscrição").isLessThanOrEqualTo(1L);
        }
    }
}
