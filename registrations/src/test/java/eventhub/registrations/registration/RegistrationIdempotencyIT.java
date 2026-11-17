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

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** T16: a mesma chave e a mesma atividade devolvem a mesma inscrição; ninguém fica com duas ativas. */
class RegistrationIdempotencyIT extends IntegrationTestBase {

    private Response post(String token, UUID activityId, String key) {
        return call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", key);
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private List<Response> parallel(int n, java.util.function.IntFunction<Response> request) throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(n);
        var futures = new ArrayList<Future<Response>>();
        for (int i = 0; i < n; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                start.await();
                return request.apply(index);
            }));
        }
        start.countDown();
        var out = new ArrayList<Response>();
        for (var f : futures) {
            out.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        return out;
    }

    @Test
    void sequentialRepeatReturnsTheSameRegistrationWithoutNewEffects() {
        var activity = replicateActivity(10, "0.00");
        var token = token("participant");

        var first = post(token, activity, "same-key");
        var second = post(token, activity, "same-key");

        assertThat(first.status()).isEqualTo(201);
        assertThat(second.status()).isEqualTo(201);
        ContractValidators.assertValidResponse("POST", "/api/registrations", 201, "application/json", second.body());
        assertThat(second.json().get("id").asString()).isEqualTo(first.json().get("id").asString());
        assertThat(second.json().get("activityId").asString()).isEqualTo(activity.toString());
        assertThat(second.json().get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM registration")).isEqualTo(1L);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(2L);
    }

    @Test
    void aPaidRepeatReturnsTheCurrentStateWithoutANewReservationOrEventEvenAfterConfirmation() {
        var activity = replicateActivity(10, "50.00");
        var token = token("participant");
        var first = post(token, activity, "paid-key");
        assertThat(first.json().get("status").asString()).isEqualTo("PENDING_PAYMENT");
        var events = count("SELECT count(*) FROM outbox");

        var pending = post(token, activity, "paid-key");
        assertThat(pending.status()).isEqualTo(201);
        assertThat(pending.json().get("id").asString()).isEqualTo(first.json().get("id").asString());
        assertThat(pending.json().get("status").asString()).isEqualTo("PENDING_PAYMENT");
        assertThat(pending.json().get("expiresAt").asString()).isEqualTo(first.json().get("expiresAt").asString());

        jdbc.sql("UPDATE registration SET status = 'CONFIRMED' WHERE id = ?::uuid").param(first.json().get("id").asString())
                .update();
        var confirmed = post(token, activity, "paid-key");
        assertThat(confirmed.status()).isEqualTo(201);
        ContractValidators.assertValidResponse("POST", "/api/registrations", 201, "application/json", confirmed.body());
        assertThat(confirmed.json().get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(confirmed.json().has("expiresAt")).isFalse();
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(events);
    }

    @Test
    void twentyIdenticalRequestsAtTheSameTimeCreateOneRegistration() throws Exception {
        var activity = replicateActivity(10, "0.00");
        var token = token("participant");

        var responses = parallel(20, i -> post(token, activity, "parallel-key"));

        assertThat(responses).allSatisfy(r -> assertThat(r.status()).isEqualTo(201));
        assertThat(responses.stream().map(r -> r.json().get("id").asString()).distinct()).hasSize(1);
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM registration")).isEqualTo(1L);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(2L);
    }

    @Test
    void sameKeyForAnotherActivityIs422AndCreatesNothing() {
        var a = replicateActivity(10, "0.00");
        var b = replicateActivity(10, "0.00");
        var token = token("participant");
        assertThat(post(token, a, "reused").status()).isEqualTo(201);

        var res = post(token, b, "reused");

        assertThat(res.status()).isEqualTo(422);
        assertThat(res.json().get("type").asString()).endsWith("/idempotency-key-reuse");
        ContractValidators.assertValidResponse("POST", "/api/registrations", 422, "application/problem+json", res.body());
        assertThat(count("SELECT count(*) FROM registration")).isEqualTo(1L);
        assertThat(reserved(b)).isZero();
    }

    @Test
    void theRepeatIsDecidedBeforeTheStateChecksAfterTheWindowClosesAndTheActivityFills() {
        var activity = replicateActivity(2, "0.00");
        var first = post(token("participant"), activity, "early-key");
        assertThat(post(Participants.token(0), activity, "other-1").status()).isEqualTo(201);
        // lotada, e agora também encerrada
        publishActivity("activity.updated.v1", activity, 2, "0.00", hoursAgo(5), java.time.Instant.now().minusSeconds(1), 2);

        var repeat = post(token("participant"), activity, "early-key");

        assertThat(repeat.status()).isEqualTo(201);
        assertThat(repeat.json().get("id").asString()).isEqualTo(first.json().get("id").asString());
        // um pedido novo, com outra chave, recebe a recusa de estado
        assertThat(post(Participants.token(1), activity, "new-key").status()).isEqualTo(422);
    }

    @Test
    void aRefusedAttemptDoesNotConsumeTheKey() {
        var activity = replicateActivity(1, "0.00");
        assertThat(post(Participants.token(0), activity, "taker").status()).isEqualTo(201);
        assertThat(post(token("participant"), activity, "retry-key").status()).isEqualTo(409);

        publishActivity("activity.updated.v1", activity, 3, "0.00", hoursAgo(1), inDays(1), 2);

        assertThat(post(token("participant"), activity, "retry-key").status()).isEqualTo(201);
    }

    @Test
    void malformedOrMissingKeyIs400AndAHundredCharactersIsAccepted() {
        var activity = replicateActivity(10, "0.00");
        var token = token("participant");
        for (var key : new String[] {"", "tem espaco", "x".repeat(101)}) {
            var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}",
                    "Idempotency-Key", key);
            assertThat(res.status()).as("chave '%s'", key).isEqualTo(400);
        }
        assertThat(call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}").status())
                .isEqualTo(400);
        assertThat(count("SELECT count(*) FROM registration")).isZero();

        assertThat(post(token, activity, "k".repeat(100)).status()).isEqualTo(201);
    }

    @Test
    void theSameKeyUsedByTwoParticipantsIsIndependent() {
        var activity = replicateActivity(10, "0.00");
        var one = post(token("participant"), activity, "shared-key");
        var two = post(Participants.token(0), activity, "shared-key");

        assertThat(one.status()).isEqualTo(201);
        assertThat(two.status()).isEqualTo(201);
        assertThat(one.json().get("id").asString()).isNotEqualTo(two.json().get("id").asString());
        assertThat(reserved(activity)).isEqualTo(2);
    }

    @Test
    void tenDifferentKeysForTheSameParticipantAndActivityLeaveOneActiveRegistration() throws Exception {
        var activity = replicateActivity(10, "0.00");
        var token = token("participant");

        var responses = parallel(10, i -> post(token, activity, "multi-" + i));

        assertThat(responses.stream().filter(r -> r.status() == 201).count()).isEqualTo(1L);
        var refused = responses.stream().filter(r -> r.status() == 409).toList();
        assertThat(refused).hasSize(9);
        assertThat(refused).allSatisfy(r -> assertThat(r.json().get("type").asString()).endsWith("/already-registered"));
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM registration")).isEqualTo(1L);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(2L);
    }
}
