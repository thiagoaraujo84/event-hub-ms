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
}
