package eventhub.core.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

class EventConcurrencyIT extends EventFixtures {

    @Test
    void concurrentPublishTransitionsOnce() throws Exception {
        var id = createEvent("organizer", DEMO, "C");
        var pool = Executors.newFixedThreadPool(4);
        var start = new CountDownLatch(1);
        var futures = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return call("POST", "/api/events/" + id + "/publish", token("organizer"), null).status();
            }));
        }
        start.countDown();
        for (var f : futures) {
            assertThat(f.get()).isEqualTo(200);
        }
        pool.shutdown();
        assertThat(outboxEnvelopes("event.published.v1")).hasSize(1);
    }
}
