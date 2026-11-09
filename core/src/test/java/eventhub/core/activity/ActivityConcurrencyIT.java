package eventhub.core.activity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import eventhub.core.event.EventFixtures;

class ActivityConcurrencyIT extends EventFixtures {

    @Test
    void concurrentPublishTransitionsOnce() throws Exception {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var id = createActivity("organizer", event, "A");
        var pool = Executors.newFixedThreadPool(4);
        var start = new CountDownLatch(1);
        var fs = new ArrayList<Future<Integer>>();
        for (int i = 0; i < 4; i++) {
            fs.add(pool.submit(() -> {
                start.await();
                return call("POST", "/api/activities/" + id + "/publish", token("organizer"), null).status();
            }));
        }
        start.countDown();
        for (var f : fs) {
            assertThat(f.get()).isEqualTo(200);
        }
        pool.shutdown();
        assertThat(outboxEnvelopes("activity.published.v1")).hasSize(1);
    }

    @Test
    void editAndPublishNeverLoseAnEvent() throws Exception {
        for (int round = 0; round < 5; round++) {
            var event = createPublishedEvent("organizer", DEMO, "E" + round);
            var id = createActivity("organizer", event, "A");
            var pool = Executors.newFixedThreadPool(2);
            var start = new CountDownLatch(1);
            var edit = pool.submit(() -> {
                start.await();
                return call("PUT", "/api/activities/" + id, token("organizer"), activityJson("Editada", "25.50", 7)).status();
            });
            var publish = pool.submit(() -> {
                start.await();
                return call("POST", "/api/activities/" + id + "/publish", token("organizer"), null).status();
            });
            start.countDown();
            assertThat(edit.get()).isEqualTo(200);
            assertThat(publish.get()).isEqualTo(200);
            pool.shutdown();

            var published = outboxEnvelopes("activity.published.v1").stream()
                    .filter(e -> e.get("aggregateId").asString().equals(id)).findFirst().orElseThrow();
            var updated = outboxEnvelopes("activity.updated.v1").stream()
                    .filter(e -> e.get("aggregateId").asString().equals(id)).toList();
            if (published.get("payload").get("capacity").asInt() == 7) {
                assertThat(updated).isEmpty();
            } else {
                assertThat(updated).hasSize(1);
                assertThat(updated.get(0).get("aggregateVersion").asLong()).isGreaterThan(published.get("aggregateVersion").asLong());
            }
        }
    }

    @Test
    void createActivityAndChangeEventPeriodNeverLeaveActivityOutside() throws Exception {
        for (int round = 0; round < 5; round++) {
            var event = createPublishedEvent("organizer", DEMO, "E" + round);
            var pool = Executors.newFixedThreadPool(2);
            var start = new CountDownLatch(1);
            var create = pool.submit(() -> {
                start.await();
                return call("POST", "/api/events/" + event + "/activities", token("organizer"), activityJson("A", "1.00", 5)).status();
            });
            var shrink = pool.submit(() -> {
                start.await();
                return call("PUT", "/api/events/" + event, token("organizer"),
                        "{\"title\":\"t\",\"description\":\"d\",\"startsAt\":\"2027-03-12T00:00:00Z\",\"endsAt\":\"2027-03-13T00:00:00Z\"}")
                        .status();
            });
            start.countDown();
            create.get();
            shrink.get();
            pool.shutdown();
            assertThat(jdbc.sql("""
                    SELECT count(*) FROM activity a JOIN event e ON e.id = a.event_id
                    WHERE a.event_id = ?::uuid AND (a.starts_at < e.starts_at OR a.ends_at > e.ends_at)
                    """).param(event).query(Long.class).single()).isZero();
        }
    }
}
