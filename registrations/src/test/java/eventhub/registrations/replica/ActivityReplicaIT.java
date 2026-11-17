package eventhub.registrations.replica;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.registrations.replica.ActivityReplica.ActivityState;
import eventhub.registrations.replica.ActivityReplica.Outcome;
import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;

@ExtendWith(OutputCaptureExtension.class)
class ActivityReplicaIT extends IntegrationTestBase {

    @Autowired
    ActivityReplica replica;

    private static ActivityState state(UUID id, int capacity) {
        var closes = Instant.now().plusSeconds(86_400);
        return new ActivityState(id, UUID.randomUUID(), UUID.randomUUID(), capacity, new BigDecimal("0.00"),
                closes.plusSeconds(86_400), closes.plusSeconds(86_400 + 7_200), Instant.now().minusSeconds(3_600), closes, false);
    }

    private java.util.Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT * FROM activity_capacity WHERE activity_id = ?").param(id).query().singleRow();
    }

    private void reserve(UUID id, int seats) {
        jdbc.sql("UPDATE activity_capacity SET reserved = ? WHERE activity_id = ?").params(seats, id).update();
    }

    private long conflicts() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'activity.capacity-conflict.v1'")
                .query(Long.class).single();
    }

    @Test
    void firstEventCreatesTheReplicaWithTheWholeState() {
        var id = UUID.randomUUID();
        var s = state(id, 30);
        assertThat(replica.apply(s, 1)).isEqualTo(Outcome.APPLIED);

        var r = row(id);
        assertThat(r.get("event_id")).isEqualTo(s.eventId());
        assertThat(r.get("organization_id")).isEqualTo(s.organizationId());
        assertThat(r.get("requested_capacity")).isEqualTo(30);
        assertThat(r.get("capacity")).isEqualTo(30);
        assertThat(r.get("reserved")).isEqualTo(0);
        assertThat((BigDecimal) r.get("price")).isEqualByComparingTo("0.00");
        assertThat(((java.sql.Timestamp) r.get("registration_closes_at")).toInstant())
                .isEqualTo(s.registrationClosesAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        assertThat(r.get("waitlist_enabled")).isEqualTo(false);
        assertThat(r.get("version")).isEqualTo(1L);
    }

    @Test
    void updatedBeforePublishedCreatesTheReplicaAndTheLatePublishedIsDiscarded() {
        var id = UUID.randomUUID();
        assertThat(replica.apply(state(id, 50), 3)).isEqualTo(Outcome.APPLIED);
        assertThat(replica.apply(state(id, 10), 2)).isEqualTo(Outcome.DISCARDED);

        assertThat(row(id).get("capacity")).isEqualTo(50);
        assertThat(row(id).get("version")).isEqualTo(3L);
    }

    @Test
    void equalOrLowerVersionIsDiscardedWithoutError() {
        var id = UUID.randomUUID();
        replica.apply(state(id, 10), 5);
        assertThat(replica.apply(state(id, 20), 5)).isEqualTo(Outcome.DISCARDED);
        assertThat(replica.apply(state(id, 20), 4)).isEqualTo(Outcome.DISCARDED);
        assertThat(row(id).get("capacity")).isEqualTo(10);
        assertThat(row(id).get("version")).isEqualTo(5L);
    }

    @Test
    void eventsNeverTouchTheOccupancy() {
        var id = UUID.randomUUID();
        replica.apply(state(id, 10), 1);
        reserve(id, 4);

        assertThat(replica.apply(state(id, 20), 2)).isEqualTo(Outcome.APPLIED);

        assertThat(row(id).get("reserved")).isEqualTo(4);
        assertThat(row(id).get("capacity")).isEqualTo(20);
        assertThat(conflicts()).isZero();
    }

    @Test
    void requestedCapacityIsStoredAsReceivedOnEveryAppliedEvent() {
        var id = UUID.randomUUID();
        replica.apply(state(id, 6), 1);
        assertThat(row(id).get("requested_capacity")).isEqualTo(6);
        replica.apply(state(id, 10), 2);
        assertThat(row(id).get("requested_capacity")).isEqualTo(10);
        assertThat(row(id).get("capacity")).isEqualTo(10);
    }

    @Test
    void capacityBelowTheOccupancyIsClampedWithAWarningAndAConflictEvent(CapturedOutput output) {
        var id = UUID.randomUUID();
        replica.apply(state(id, 10), 1);
        reserve(id, 4);

        assertThat(replica.apply(state(id, 2), 3)).isEqualTo(Outcome.CONFLICT);

        var r = row(id);
        assertThat(r.get("capacity")).isEqualTo(4);
        assertThat(r.get("requested_capacity")).isEqualTo(2);
        assertThat(r.get("reserved")).isEqualTo(4);
        assertThat(output.getAll()).contains("\"level\":\"WARN\"").contains("Conflito de capacidade");

        var envelopes = outboxEnvelopes("activity.capacity-conflict.v1");
        assertThat(envelopes).hasSize(1);
        var env = envelopes.get(0);
        assertThat(env.get("aggregateId").asString()).isEqualTo(id.toString());
        assertThat(env.get("aggregateVersion").asLong()).isEqualTo(3L);
        assertThat(env.get("payload").get("requestedCapacity").asInt()).isEqualTo(2);
        assertThat(env.get("payload").get("appliedCapacity").asInt()).isEqualTo(4);
        assertThat(env.get("payload").get("reserved").asInt()).isEqualTo(4);
        ContractValidators.assertValidEvent("activity.capacity-conflict.v1", env);
    }

    @Test
    void capacityEqualToTheOccupancyIsNotAConflict() {
        var id = UUID.randomUUID();
        replica.apply(state(id, 10), 1);
        reserve(id, 4);
        assertThat(replica.apply(state(id, 4), 2)).isEqualTo(Outcome.APPLIED);
        assertThat(conflicts()).isZero();
    }

    @Test
    void aLaterRaiseRestoresTheEffectiveCapacity() {
        var id = UUID.randomUUID();
        replica.apply(state(id, 10), 1);
        reserve(id, 4);
        replica.apply(state(id, 2), 2);
        replica.apply(state(id, 10), 3);
        assertThat(row(id).get("capacity")).isEqualTo(10);
        assertThat(row(id).get("requested_capacity")).isEqualTo(10);
    }

    @Test
    void reservationsRacingWithAReductionNeverBreakTheCapacityInvariant() throws Exception {
        var id = UUID.randomUUID();
        replica.apply(state(id, 40), 1);
        var failures = new AtomicInteger();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(8);
        for (int i = 0; i < 8; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    for (int n = 0; n < 5; n++) {
                        jdbc.sql("UPDATE activity_capacity SET reserved = reserved + 1 "
                                + "WHERE activity_id = ? AND reserved < capacity").param(id).update();
                    }
                } catch (Exception e) {
                    failures.incrementAndGet();
                }
            });
        }
        pool.submit(() -> {
            try {
                start.await();
                replica.apply(state(id, 3), 2);
            } catch (Exception e) {
                failures.incrementAndGet();
            }
        });
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(failures.get()).isZero();
        var r = row(id);
        assertThat((Integer) r.get("reserved")).isLessThanOrEqualTo((Integer) r.get("capacity"));
        assertThat(r.get("requested_capacity")).isEqualTo(3);
        assertThat(OffsetDateTime.now(ZoneOffset.UTC)).isNotNull();
    }
}
