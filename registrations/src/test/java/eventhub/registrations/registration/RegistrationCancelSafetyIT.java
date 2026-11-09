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

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** US2 (T11, T12, SC-004): só o dono cancela, só até o início, e repetir não libera outra vaga nem publica outro evento. */
class RegistrationCancelSafetyIT extends IntegrationTestBase {

    private UUID registered(String token, UUID activityId) {
        var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        return UUID.fromString(res.json().get("id").asString());
    }

    private Response cancel(String token, Object registrationId) {
        return call("POST", "/api/registrations/" + registrationId + "/cancel", token, null);
    }

    private long cancelledEvents() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'registration.cancelled.v1'").query(Long.class).single();
    }

    private java.util.Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT status, version FROM registration WHERE id = ?").param(id).query().singleRow();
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

    private void assertUnchanged(UUID id, UUID activity, String status, long version, int reserved, long events) {
        assertThat(row(id).get("status")).isEqualTo(status);
        assertThat(row(id).get("version")).isEqualTo(version);
        assertThat(reserved(activity)).isEqualTo(reserved);
        assertThat(cancelledEvents()).isEqualTo(events);
    }

    @Test
    void repeatingTheCancellationReturns200WithoutAnyNewEffect() {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);
        assertThat(cancel(token("participant"), id).status()).isEqualTo(200);

        var again = cancel(token("participant"), id);

        assertThat(again.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("POST", "/api/registrations/" + id + "/cancel", 200,
                "application/json", again.body());
        assertThat(again.json().get("status").asString()).isEqualTo("CANCELLED");
        assertUnchanged(id, activity, "CANCELLED", 3L, 0, 1L);
    }

    @Test
    void twoSimultaneousCancellationsReleaseOneSeatAndRecordOneEvent() throws Exception {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);
        registered(Participants.token(0), activity);
        var token = token("participant");

        var statuses = parallel(List.<Callable<Integer>>of(() -> cancel(token, id).status(),
                () -> cancel(token, id).status()));

        assertThat(statuses).containsExactly(200, 200);
        assertUnchanged(id, activity, "CANCELLED", 3L, 1, 1L);
    }

    @Test
    void afterTheActivityStartsTheCancellationIs422AndNothingChanges() {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);
        startActivityNow(activity);

        var res = cancel(token("participant"), id);

        assertThat(res.status()).isEqualTo(422);
        assertThat(res.json().get("type").asString()).endsWith("/cancellation-closed");
        ContractValidators.assertValidResponse("POST", "/api/registrations/" + id + "/cancel", 422,
                "application/problem+json", res.body());
        assertUnchanged(id, activity, "CONFIRMED", 2L, 1, 0L);
    }

    @Test
    void repeatingAnEarlierCancellationAfterTheStartIsStill200() {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);
        assertThat(cancel(token("participant"), id).status()).isEqualTo(200);
        startActivityNow(activity);

        var res = cancel(token("participant"), id);

        assertThat(res.status()).isEqualTo(200);
        assertThat(res.json().get("status").asString()).isEqualTo("CANCELLED");
        assertUnchanged(id, activity, "CANCELLED", 3L, 0, 1L);
    }

    @Test
    void anotherParticipantOrAnUnknownIdIs404WithoutEffect() {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);

        var foreign = cancel(Participants.token(0), id);
        assertThat(foreign.status()).isEqualTo(404);
        assertThat(foreign.json().get("type").asString()).endsWith("/not-found");
        ContractValidators.assertValidResponse("POST", "/api/registrations/" + id + "/cancel", 404,
                "application/problem+json", foreign.body());
        assertThat(cancel(token("participant"), UUID.randomUUID()).status()).isEqualTo(404);
        assertUnchanged(id, activity, "CONFIRMED", 2L, 1, 0L);
    }

    @Test
    void organizerAdminAndARoleLessTokenAre403() throws Exception {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);

        for (var token : new String[] {token("organizer"), token("admin"), tokenWithoutRoles()}) {
            var res = cancel(token, id);
            assertThat(res.status()).isEqualTo(403);
            assertThat(res.header("Content-Type")).contains("application/problem+json");
        }
        assertUnchanged(id, activity, "CONFIRMED", 2L, 1, 0L);
    }

    @Test
    void missingInvalidExpiredOrForeignTokensAre401() throws Exception {
        var activity = replicateActivity(5, "0.00");
        var id = registered(token("participant"), activity);

        for (var token : new String[] {null, "not.a.jwt", expiredToken(), tokenFromOtherRealm()}) {
            var res = cancel(token, id);
            assertThat(res.status()).isEqualTo(401);
            ContractValidators.assertValidResponse("POST", "/api/registrations/" + id + "/cancel", 401,
                    "application/problem+json", res.body());
        }
        assertUnchanged(id, activity, "CONFIRMED", 2L, 1, 0L);
    }

    @Test
    void anIdThatIsNotAUuidIs400() {
        var res = cancel(token("participant"), "nao-e-uuid");
        assertThat(res.status()).isEqualTo(400);
        assertThat(res.json().get("type").asString()).endsWith("/validation");
    }

    @Test
    void cancellingTwoDistinctRegistrationsInParallelReleasesTwoSeats() throws Exception {
        var activity = replicateActivity(2, "0.00");
        var a = registered(Participants.token(0), activity);
        var b = registered(Participants.token(1), activity);

        var statuses = parallel(List.<Callable<Integer>>of(() -> cancel(Participants.token(0), a).status(),
                () -> cancel(Participants.token(1), b).status()));

        assertThat(statuses).containsExactly(200, 200);
        assertThat(reserved(activity)).isZero();
        assertThat(cancelledEvents()).isEqualTo(2L);
    }
}
