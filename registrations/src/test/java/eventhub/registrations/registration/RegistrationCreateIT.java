package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

class RegistrationCreateIT extends IntegrationTestBase {

    private static final UUID PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private static String key() {
        return "k-" + UUID.randomUUID();
    }

    private Response register(String token, UUID activityId, String key, String... extra) {
        var headers = new String[extra.length + 2];
        headers[0] = "Idempotency-Key";
        headers[1] = key;
        System.arraycopy(extra, 0, headers, 2, extra.length);
        return call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}", headers);
    }

    private int reserved(UUID activityId) {
        return jdbc.sql("SELECT reserved FROM activity_capacity WHERE activity_id = ?").param(activityId)
                .query(Integer.class).single();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private static String problemType(Response res) {
        return res.json().get("type").asString();
    }

    private void assertNothingChanged(UUID activityId, int reservedBefore) {
        assertThat(count("SELECT count(*) FROM registration")).isZero();
        assertThat(count("SELECT count(*) FROM outbox")).isZero();
        assertThat(reserved(activityId)).isEqualTo(reservedBefore);
    }

    @Test
    void freeActivityWithRoomConfirmsTheRegistrationAndReservesTheSeat() {
        var activity = replicateActivity(10, "0.00");
        var correlation = UUID.randomUUID().toString();

        var res = register(token("participant"), activity, key(), "X-Correlation-Id", correlation);

        assertThat(res.status()).isEqualTo(201);
        ContractValidators.assertValidResponse("POST", "/api/registrations", 201, "application/json", res.body());
        var body = res.json();
        assertThat(body.get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(body.get("activityId").asString()).isEqualTo(activity.toString());
        var registrationId = UUID.fromString(body.get("id").asString());
        assertThat(OffsetDateTime.parse(body.get("createdAt").asString())).isNotNull();

        assertThat(reserved(activity)).isEqualTo(1);
        var row = jdbc.sql("SELECT * FROM registration WHERE id = ?").param(registrationId).query().singleRow();
        assertThat(row.get("participant_id")).isEqualTo(PARTICIPANT);
        assertThat(row.get("status")).isEqualTo("CONFIRMED");
        assertThat(row.get("version")).isEqualTo(2L);
        assertThat(row.get("correlation_id").toString()).isEqualTo(correlation);
    }

    @Test
    void theTwoDomainEventsAreRecordedWithIncreasingVersions() {
        var activity = replicateActivity(10, "0.00");
        var res = register(token("participant"), activity, key());
        var registrationId = res.json().get("id").asString();

        var created = outboxEnvelopes("registration.created.v1");
        var confirmed = outboxEnvelopes("registration.confirmed.v1");
        assertThat(created).hasSize(1);
        assertThat(confirmed).hasSize(1);
        assertThat(created.get(0).get("aggregateId").asString()).isEqualTo(registrationId);
        assertThat(created.get(0).get("aggregateVersion").asLong()).isEqualTo(1L);
        assertThat(created.get(0).get("payload").get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(confirmed.get(0).get("aggregateId").asString()).isEqualTo(registrationId);
        assertThat(confirmed.get(0).get("aggregateVersion").asLong()).isEqualTo(2L);
        assertThat(created.get(0).get("aggregateVersion").asLong())
                .isLessThan(confirmed.get(0).get("aggregateVersion").asLong());
        assertThat(created.get(0).get("payload").get("participantId").asString()).isEqualTo(PARTICIPANT.toString());
        ContractValidators.assertValidEvent("registration.created.v1", created.get(0));
        ContractValidators.assertValidEvent("registration.confirmed.v1", confirmed.get(0));
    }

    @Test
    void paidActivityIs422() {
        var activity = replicateActivity(10, "0.01");
        var res = register(token("participant"), activity, key());
        assertThat(res.status()).isEqualTo(422);
        assertThat(problemType(res)).endsWith("/paid-activity-not-supported");
        ContractValidators.assertValidResponse("POST", "/api/registrations", 422, "application/problem+json", res.body());
        assertNothingChanged(activity, 0);
    }

    @Test
    void beforeTheOpeningIs422NotOpen() {
        var activity = UUID.randomUUID();
        publishActivity("activity.published.v1", activity, 10, "0.00", inDays(1), inDays(2), 1);
        var res = register(token("participant"), activity, key());
        assertThat(res.status()).isEqualTo(422);
        assertThat(problemType(res)).endsWith("/registration-not-open");
        assertNothingChanged(activity, 0);
    }

    @Test
    void afterTheClosingIs422Closed() {
        var activity = UUID.randomUUID();
        publishActivity("activity.published.v1", activity, 10, "0.00", hoursAgo(5), Instant.now().minusSeconds(1), 1);
        var res = register(token("participant"), activity, key());
        assertThat(res.status()).isEqualTo(422);
        assertThat(problemType(res)).endsWith("/registration-closed");
        assertNothingChanged(activity, 0);
    }

    @Test
    void justBeforeTheClosingIsAccepted() {
        var activity = UUID.randomUUID();
        publishActivity("activity.published.v1", activity, 10, "0.00", hoursAgo(5), Instant.now().plusSeconds(60), 1);
        assertThat(register(token("participant"), activity, key()).status()).isEqualTo(201);
    }

    @Test
    void unknownActivityIs404() {
        var res = register(token("participant"), UUID.randomUUID(), key());
        assertThat(res.status()).isEqualTo(404);
        assertThat(problemType(res)).endsWith("/not-found");
        assertThat(count("SELECT count(*) FROM registration")).isZero();
    }

    @Test
    void fullActivityIs409EvenWithAWaitlist() {
        var activity = UUID.randomUUID();
        var payload = new java.util.LinkedHashMap<>(activityPayload(activity, 1, "0.00", hoursAgo(1), inDays(1)));
        payload.put("waitlistEnabled", true);
        publishCoreEvent("activity.published.v1", activity.toString(), 1, payload);
        awaitReplicaVersion(activity, 1);

        assertThat(register(token("participant"), activity, key()).status()).isEqualTo(201);
        var res = register(Participants.token(0), activity, key());

        assertThat(res.status()).isEqualTo(409);
        assertThat(problemType(res)).endsWith("/activity-full");
        ContractValidators.assertValidResponse("POST", "/api/registrations", 409, "application/problem+json", res.body());
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM registration")).isEqualTo(1L);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(2L);
    }

    @Test
    void secondRequestOfTheSameParticipantWithAnotherKeyIs409AlreadyRegistered() {
        var activity = replicateActivity(10, "0.00");
        assertThat(register(token("participant"), activity, key()).status()).isEqualTo(201);

        var res = register(token("participant"), activity, key());

        assertThat(res.status()).isEqualTo(409);
        assertThat(problemType(res)).endsWith("/already-registered");
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM registration")).isEqualTo(1L);
    }

    @Test
    void invalidHeaderOrBodyIs400AndLeavesNothing() {
        var activity = replicateActivity(10, "0.00");
        var token = token("participant");
        var missingKey = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activity + "\"}");
        assertThat(missingKey.status()).isEqualTo(400);
        assertThat(missingKey.json().get("errors").get(0).get("field").asString()).isEqualTo("Idempotency-Key");
        assertThat(register(token, activity, "chave com espaco").status()).isEqualTo(400);

        var k = key();
        for (var body : new String[] {"", "{}", "{\"activityId\":\"abc\"}", "{ nao e json",
            "{\"activityId\":\"" + activity + "\",\"participantId\":\"" + UUID.randomUUID() + "\"}",
            "{\"activityId\":\"" + activity + "\",\"extra\":1}"}) {
            var res = call("POST", "/api/registrations", token, body, "Idempotency-Key", k);
            assertThat(res.status()).as(body).isEqualTo(400);
            assertThat(problemType(res)).as(body).endsWith("/validation");
        }
        assertNothingChanged(activity, 0);
    }

    @Test
    void emptyActivityIdReportsTheFieldError() {
        var res = call("POST", "/api/registrations", token("participant"), "{}", "Idempotency-Key", key());
        assertThat(res.status()).isEqualTo(400);
        ContractValidators.assertValidResponse("POST", "/api/registrations", 400, "application/problem+json", res.body());
        assertThat(res.json().get("errors").get(0).get("field").asString()).isEqualTo("activityId");
    }

    @Test
    void nonJsonContentTypeIs415() {
        var activity = replicateActivity(10, "0.00");
        var res = call("POST", "/api/registrations", token("participant"), "activityId=" + activity,
                "Content-Type", "text/plain", "Idempotency-Key", key());
        assertThat(res.status()).isEqualTo(415);
        assertThat(problemType(res)).endsWith("/unsupported-media-type");
        assertNothingChanged(activity, 0);
    }
}
