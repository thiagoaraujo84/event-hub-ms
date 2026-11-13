package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/**
 * US4.6, SC-003 (T08 estendido): criações, cancelamentos e aumentos de capacidade em paralelo nunca deixam vaga livre
 * com fila, nem ocupação acima da capacidade; o timeout de 60 s por tarefa prova a ausência de deadlock.
 */
class WaitlistConcurrencyIT extends IntegrationTestBase {

    private static final int CAPACITY = 5;
    private static final int CREATIONS = 20;
    private static final int CANCELS = 3;
    private static final int LATE_CREATIONS = 5;

    private Response register(String token, UUID activityId) {
        return call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
    }

    private Response cancel(String token, UUID id) {
        return call("POST", "/api/registrations/" + id + "/cancel", token, null);
    }

    private static <T> List<T> parallel(List<Callable<T>> tasks) throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(tasks.size());
        var futures = new ArrayList<Future<T>>();
        for (var task : tasks) {
            futures.add(pool.submit(() -> {
                start.await();
                return task.call();
            }));
        }
        start.countDown();
        var out = new ArrayList<T>();
        for (var f : futures) {
            out.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return out;
    }

    private long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    private void assertQueueInvariant(UUID activity) {
        var row = jdbc.sql("SELECT capacity, reserved FROM activity_capacity WHERE activity_id = ?").param(activity)
                .query().singleRow();
        var capacity = (Integer) row.get("capacity");
        var reserved = (Integer) row.get("reserved");
        // I1: a ocupação é PENDING_PAYMENT + CONFIRMED; I3 vale com a janela aberta e antes do início (exceção da FR-013)
        var occupying = count("SELECT count(*) FROM registration WHERE activity_id = ? "
                + "AND status IN ('PENDING_PAYMENT', 'CONFIRMED')", activity);
        assertThat(occupying).isLessThanOrEqualTo(capacity);
        assertThat(reserved).isEqualTo((int) occupying);
        if (!queue(activity).isEmpty()) {
            assertThat(reserved).as("fila não vazia implica sem vaga livre").isEqualTo(capacity);
        }
        assertThat(count("SELECT count(*) - count(DISTINCT waitlist_seq) FROM registration WHERE activity_id = ? "
                + "AND waitlist_seq IS NOT NULL", activity)).isZero();
    }

    private long promotedIn(UUID activity) {
        return count("SELECT count(*) FROM outbox WHERE type = 'registration.promoted.v1' AND payload->>'activityId' = ?",
                activity.toString());
    }

    @Test
    void creationsAndCancellationsInParallelKeepTheQueueInvariant() throws Exception {
        Participants.token(CREATIONS + LATE_CREATIONS - 1);
        for (int round = 0; round < 3; round++) {
            var activity = replicateActivity(CAPACITY, "0.00", true);

            var created = parallel(java.util.stream.IntStream.range(0, CREATIONS)
                    .<Callable<Response>>mapToObj(i -> () -> register(Participants.token(i), activity)).toList());

            assertThat(created).allSatisfy(r -> assertThat(r.status()).isEqualTo(201));
            assertThat(created.stream().filter(r -> r.json().get("status").asString().equals("CONFIRMED")).count())
                    .isEqualTo(CAPACITY);
            assertQueueInvariant(activity);

            var queueBefore = queue(activity);
            var toCancel = new ArrayList<Callable<Response>>();
            for (int i = 0; i < CREATIONS && toCancel.size() < CANCELS; i++) {
                var res = created.get(i);
                if (res.json().get("status").asString().equals("CONFIRMED")) {
                    var token = Participants.token(i);
                    var id = UUID.fromString(res.json().get("id").asString());
                    toCancel.add(() -> cancel(token, id));
                }
            }
            var tasks = new ArrayList<>(toCancel);
            for (int i = CREATIONS; i < CREATIONS + LATE_CREATIONS; i++) {
                var token = Participants.token(i);
                tasks.add(() -> register(token, activity));
            }

            var results = parallel(tasks);

            assertThat(results).allSatisfy(r -> assertThat(r.status()).as(r.body()).isIn(200, 201));
            assertQueueInvariant(activity);
            assertThat(promotedIn(activity)).as("uma promoção por vaga liberada").isEqualTo(CANCELS);
            var promoted = jdbc.sql("SELECT aggregate_id FROM outbox WHERE type = 'registration.promoted.v1' "
                    + "AND payload->>'activityId' = ? ORDER BY id").param(activity.toString())
                    .query(String.class).list().stream().map(UUID::fromString).toList();
            assertThat(promoted).as("os primeiros da fila, na ordem de entrada")
                    .containsExactlyElementsOf(queueBefore.subList(0, CANCELS));
        }
    }

    @Test
    void capacityIncreasesDuringCreationsAndCancellationsKeepTheQueueInvariant() throws Exception {
        Participants.token(CREATIONS + LATE_CREATIONS - 1);
        var activity = replicateActivity(CAPACITY, "0.00", true);
        var created = parallel(java.util.stream.IntStream.range(0, CREATIONS)
                .<Callable<Response>>mapToObj(i -> () -> register(Participants.token(i), activity)).toList());
        var queueBefore = queue(activity);

        var tasks = new ArrayList<Callable<Integer>>();
        for (int i = 0, cancels = 0; i < CREATIONS && cancels < CANCELS; i++) {
            if (created.get(i).json().get("status").asString().equals("CONFIRMED")) {
                var token = Participants.token(i);
                var id = UUID.fromString(created.get(i).json().get("id").asString());
                tasks.add(() -> cancel(token, id).status());
                cancels++;
            }
        }
        for (int i = CREATIONS; i < CREATIONS + LATE_CREATIONS; i++) {
            var token = Participants.token(i);
            tasks.add(() -> register(token, activity).status());
        }
        tasks.add(() -> {
            publishCoreEvent("activity.updated.v1", activity.toString(), 2,
                    activityPayload(activity, CAPACITY + 2, "0.00", hoursAgo(1), inDays(1), true));
            publishCoreEvent("activity.updated.v1", activity.toString(), 3,
                    activityPayload(activity, CAPACITY + 4, "0.00", hoursAgo(1), inDays(1), true));
            return 200;
        });

        var statuses = parallel(tasks);
        awaitReplicaVersion(activity, 3);

        assertThat(statuses).allSatisfy(s -> assertThat(s).isIn(200, 201));
        assertQueueInvariant(activity);
        assertThat(reserved(activity)).isEqualTo(CAPACITY + 4);
        var promoted = jdbc.sql("SELECT aggregate_id FROM outbox WHERE type = 'registration.promoted.v1' "
                + "AND payload->>'activityId' = ? ORDER BY id").param(activity.toString())
                .query(String.class).list().stream().map(UUID::fromString).toList();
        assertThat(promoted).as("uma promoção por vaga liberada ou nova, na ordem da fila")
                .containsExactlyElementsOf(queueBefore.subList(0, CANCELS + 4));
    }

    @Test
    void paidCreationsCancellationsAndApprovalsInParallelKeepTheOccupancyAndQueueInvariants() throws Exception {
        Participants.token(CREATIONS + LATE_CREATIONS - 1);
        var activity = replicateActivity(CAPACITY, "50.00", true);
        var created = parallel(java.util.stream.IntStream.range(0, CREATIONS)
                .<Callable<Response>>mapToObj(i -> () -> register(Participants.token(i), activity)).toList());
        assertThat(created.stream().filter(r -> r.json().get("status").asString().equals("PENDING_PAYMENT")).count())
                .isEqualTo(CAPACITY);
        assertQueueInvariant(activity);

        var tasks = new ArrayList<Callable<Response>>();
        var approvals = new ArrayList<UUID>();
        var pending = 0;
        for (int i = 0; i < CREATIONS; i++) {
            var res = created.get(i);
            if (!res.json().get("status").asString().equals("PENDING_PAYMENT")) {
                continue;
            }
            var id = UUID.fromString(res.json().get("id").asString());
            var token = Participants.token(i);
            if (pending++ < CANCELS) {
                tasks.add(() -> cancel(token, id));
            } else {
                tasks.add(() -> {
                    var payload = new java.util.LinkedHashMap<String, Object>();
                    payload.put("registrationId", id.toString());
                    payload.put("paymentId", UUID.randomUUID().toString());
                    payload.put("amount", "50.00");
                    synchronized (approvals) {
                        approvals.add(publishEvent("payments.events", "payment.approved.v1",
                                payload.get("paymentId").toString(), 3, payload, UUID.randomUUID()));
                    }
                    return new Response(200, "{}", null);
                });
            }
        }
        for (int i = CREATIONS; i < CREATIONS + LATE_CREATIONS; i++) {
            var token = Participants.token(i);
            tasks.add(() -> register(token, activity));
        }

        var results = parallel(tasks);

        assertThat(results).allSatisfy(r -> assertThat(r.status()).as(r.body()).isIn(200, 201));
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).until(() -> approvals.stream()
                .allMatch(m -> count("SELECT count(*) FROM processed_events WHERE message_id = ?", m) == 1L));
        assertQueueInvariant(activity);
        assertThat(promotedIn(activity)).as("uma promoção por vaga liberada").isEqualTo(CANCELS);
        assertThat(count("SELECT count(*) FROM outbox WHERE type = 'payment.requested.v1' AND payload->>'registrationId' IN "
                + "(SELECT id::text FROM registration WHERE activity_id = ?)", activity))
                .as("um pedido por reserva paga: criação ou promoção").isEqualTo(CAPACITY + CANCELS);
    }

    @Test
    void cancellingAndRegisteringTheSameParticipantInParallelNeitherLocksNorDuplicates() throws Exception {
        for (int round = 0; round < 5; round++) {
            var activity = replicateActivity(1, "0.00", true);
            var id = UUID.fromString(register(token("participant"), activity).json().get("id").asString());
            var token = token("participant");

            var results = parallel(List.<Callable<Response>>of(() -> cancel(token, id), () -> register(token, activity)));

            assertThat(results.get(0).status()).isEqualTo(200);
            assertThat(results.get(1).status()).as(results.get(1).body()).isIn(201, 409);
            assertThat(count("SELECT count(*) FROM registration WHERE activity_id = ? "
                    + "AND status IN ('WAITLISTED', 'PENDING_PAYMENT', 'CONFIRMED')", activity))
                    .isEqualTo(results.get(1).status() == 201 ? 1L : 0L);
            assertQueueInvariant(activity);
        }
    }

    @Test
    void twoCancellationsInParallelPromoteTheFirstTwoOfTheQueue() throws Exception {
        var activity = replicateActivity(2, "0.00", true);
        var a = UUID.fromString(register(Participants.token(0), activity).json().get("id").asString());
        var b = UUID.fromString(register(Participants.token(1), activity).json().get("id").asString());
        var q = new ArrayList<UUID>();
        for (int i = 2; i < 5; i++) {
            q.add(UUID.fromString(register(Participants.token(i), activity).json().get("id").asString()));
        }

        var results = parallel(List.<Callable<Response>>of(() -> cancel(Participants.token(0), a),
                () -> cancel(Participants.token(1), b)));

        assertThat(results).allSatisfy(r -> assertThat(r.status()).isEqualTo(200));
        assertThat(queue(activity)).containsExactly(q.get(2));
        assertThat(count("SELECT count(*) FROM registration WHERE id IN (?, ?) AND status = 'CONFIRMED'", q.get(0), q.get(1)))
                .isEqualTo(2L);
        assertQueueInvariant(activity);
    }
}
