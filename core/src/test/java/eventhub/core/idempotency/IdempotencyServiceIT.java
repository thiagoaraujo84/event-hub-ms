package eventhub.core.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;

import eventhub.common.web.ProblemException;
import eventhub.core.support.IntegrationTestBase;

class IdempotencyServiceIT extends IntegrationTestBase {

    @Autowired
    IdempotencyService idempotency;

    @Autowired
    TransactionTemplate tx;

    private final UUID user = UUID.randomUUID();
    private static final String PATH = "/api/organizations/x/events";

    /** Simula a criação: grava uma linha "recurso" (usa a outbox) só quando a chave não é repetição. */
    private Optional<IdempotencyService.Replay> create(UUID userId, String key, String body) {
        return tx.execute(s -> {
            var resourceId = UUID.randomUUID();
            var replay = idempotency.begin(userId, key, "POST", PATH, body, resourceId);
            if (replay.isEmpty()) {
                jdbc.sql("INSERT INTO outbox (message_id, type, aggregate_id, aggregate_version, payload, correlation_id, occurred_at)"
                        + " VALUES (?, 'test.created.v1', ?, 1, '{}'::jsonb, ?, now())")
                        .params(UUID.randomUUID(), resourceId.toString(), UUID.randomUUID()).update();
                if (key != null) {
                    idempotency.complete(userId, key, "{\"id\":\"" + resourceId + "\"}");
                }
            }
            return replay;
        });
    }

    private long created() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'test.created.v1'").query(Long.class).single();
    }

    @Test
    void sameKeyAndBodyReplaysOriginalResponse() {
        assertThat(create(user, "k1", "{\"a\":1,\"b\":2}")).isEmpty();
        var replay = create(user, "k1", "{\"b\":2, \"a\":1}");

        assertThat(replay).isPresent();
        assertThat(replay.get().responseBody()).contains(replay.get().resourceId().toString());
        assertThat(created()).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentBodyIs422() {
        create(user, "k2", "{\"a\":1}");
        assertThatThrownBy(() -> create(user, "k2", "{\"a\":2}"))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
                    assertThat(e.type()).isEqualTo("idempotency-key-reuse");
                });
    }

    @Test
    void sameKeyDifferentPathIs422() {
        create(user, "k3", "{}");
        assertThatThrownBy(() -> tx.executeWithoutResult(s ->
                idempotency.begin(user, "k3", "POST", "/api/events/y/activities", "{}", UUID.randomUUID())))
                .isInstanceOf(ProblemException.class);
    }

    @Test
    void keyIsPerUser() {
        assertThat(create(user, "k4", "{}")).isEmpty();
        assertThat(create(UUID.randomUUID(), "k4", "{}")).isEmpty();
        assertThat(created()).isEqualTo(2);
    }

    @Test
    void concurrentCallsCreateOneResource() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        List<Future<Optional<IdempotencyService.Replay>>> futures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return create(user, "k5", "{\"a\":1}");
            }));
        }
        start.countDown();
        int replays = 0;
        for (var f : futures) {
            if (f.get().isPresent()) {
                replays++;
            }
        }
        pool.shutdown();
        assertThat(created()).isEqualTo(1);
        assertThat(replays).isEqualTo(1);
    }

    @Test
    void rollbackDoesNotConsumeKey() {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            idempotency.begin(user, "k6", "POST", PATH, "{}", UUID.randomUUID());
            throw new IllegalStateException("validação falhou");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(create(user, "k6", "{}")).isEmpty();
    }

    @Test
    void invalidKeyIs400() {
        for (var key : new String[] {"", "tem espaço", "x".repeat(101), "acentuação"}) {
            assertThatThrownBy(() -> tx.executeWithoutResult(s ->
                    idempotency.begin(user, key, "POST", PATH, "{}", UUID.randomUUID())))
                    .as(key)
                    .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }

    @Test
    void absentKeyAlwaysProceeds() {
        assertThat(create(user, null, "{}")).isEmpty();
        assertThat(create(user, null, "{}")).isEmpty();
        assertThat(created()).isEqualTo(2);
    }
}
