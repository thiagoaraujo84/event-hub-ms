package eventhub.registrations.replica;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import eventhub.common.outbox.OutboxWriter;
import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;
import eventhub.registrations.support.Participants;

/** US5 (T27, SC-005): um aumento de capacidade promove da fila, em FIFO, na mesma transação da réplica. */
class CapacityIncreasePromotionIT extends IntegrationTestBase {

    private static final String DLQ = "registrations.core.dlq";

    @MockitoSpyBean
    OutboxWriter outbox;

    @AfterEach
    void drainDlq() {
        while (rabbit.receive(DLQ) != null) {
            // não vaza para o próximo teste
        }
    }

    private UUID registered(String token, UUID activityId, String expectedStatus) {
        var res = call("POST", "/api/registrations", token, "{\"activityId\":\"" + activityId + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.status()).as(res.body()).isEqualTo(201);
        assertThat(res.json().get("status").asString()).isEqualTo(expectedStatus);
        return UUID.fromString(res.json().get("id").asString());
    }

    private void cancel(String token, UUID id) {
        assertThat(call("POST", "/api/registrations/" + id + "/cancel", token, null).status()).isEqualTo(200);
    }

    private static Map<String, Object> payload(UUID activity, int capacity, boolean waitlist) {
        return activityPayload(activity, capacity, "0.00", hoursAgo(1), inDays(1), waitlist);
    }

    private void update(UUID activity, long version, Map<String, Object> payload, UUID correlation) {
        publishCoreEvent(UUID.randomUUID(), "activity.updated.v1", activity.toString(), version, payload, correlation);
        awaitReplicaVersion(activity, version);
    }

    private void update(UUID activity, long version, int capacity) {
        update(activity, version, payload(activity, capacity, true), UUID.randomUUID());
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM registration WHERE id = ?").param(id).query(String.class).single();
    }

    private int capacity(UUID activity) {
        return jdbc.sql("SELECT capacity FROM activity_capacity WHERE activity_id = ?").param(activity)
                .query(Integer.class).single();
    }

    private long promotedCount() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'registration.promoted.v1'").query(Long.class).single();
    }

    /** Atividade de capacidade 1 com fila: o participante de seed confirmado e {@code waiting} na fila, em ordem. */
    private List<UUID> fullWithQueue(UUID activity, int waiting) {
        publishActivity("activity.published.v1", activity, 1, "0.00", hoursAgo(1), inDays(1), 1, true);
        registered(token("participant"), activity, "CONFIRMED");
        var queue = new java.util.ArrayList<UUID>();
        for (int i = 0; i < waiting; i++) {
            queue.add(registered(Participants.token(i), activity, "WAITLISTED"));
        }
        return queue;
    }

    @Test
    void anIncreasePromotesMinOfNewSeatsAndQueueInArrivalOrder() {
        var activity = UUID.randomUUID();
        var queue = fullWithQueue(activity, 3);
        var correlation = UUID.randomUUID();

        update(activity, 2, payload(activity, 3, true), correlation);

        assertThat(status(queue.get(0))).isEqualTo("CONFIRMED");
        assertThat(status(queue.get(1))).isEqualTo("CONFIRMED");
        assertThat(queue(activity)).containsExactly(queue.get(2));
        assertThat(reserved(activity)).isEqualTo(3);
        assertThat(capacity(activity)).isEqualTo(3);
        var promoted = outboxEnvelopes("registration.promoted.v1");
        var confirmed = outboxEnvelopes("registration.confirmed.v1").stream()
                .filter(e -> e.get("aggregateVersion").asLong() == 3L).toList();
        assertThat(promoted).extracting(e -> e.get("aggregateId").asString())
                .containsExactly(queue.get(0).toString(), queue.get(1).toString());
        assertThat(confirmed).extracting(e -> e.get("aggregateId").asString())
                .containsExactly(queue.get(0).toString(), queue.get(1).toString());
        for (var e : promoted) {
            ContractValidators.assertValidEvent("registration.promoted.v1", e);
            assertThat(e.get("correlationId").asString()).isEqualTo(correlation.toString());
        }
        for (var e : confirmed) {
            assertThat(e.get("correlationId").asString()).isEqualTo(correlation.toString());
        }
    }

    /** Atividade paga de capacidade 1 com fila: o participante de seed em PENDING_PAYMENT e {@code waiting} na fila. */
    private List<UUID> paidFullWithQueue(UUID activity, Instant closesAt, int waiting) {
        publishActivity("activity.published.v1", activity, 1, "50.00", hoursAgo(1), closesAt, 1, true);
        registered(token("participant"), activity, "PENDING_PAYMENT");
        var queue = new java.util.ArrayList<UUID>();
        for (int i = 0; i < waiting; i++) {
            queue.add(registered(Participants.token(i), activity, "WAITLISTED"));
        }
        return queue;
    }

    @Test
    void anIncreaseInAPaidActivityPromotesToPendingPaymentWithAChargeRequestEach() {
        var activity = UUID.randomUUID();
        var closesAt = inDays(1);
        var queue = paidFullWithQueue(activity, closesAt, 3);
        var requestsBefore = outboxEnvelopes("payment.requested.v1").size();
        var correlation = UUID.randomUUID();

        update(activity, 2, activityPayload(activity, 3, "50.00", hoursAgo(1), closesAt, true), correlation);

        assertThat(status(queue.get(0))).isEqualTo("PENDING_PAYMENT");
        assertThat(status(queue.get(1))).isEqualTo("PENDING_PAYMENT");
        assertThat(queue(activity)).containsExactly(queue.get(2));
        assertThat(reserved(activity)).isEqualTo(3);
        var requests = outboxEnvelopes("payment.requested.v1").subList(requestsBefore, requestsBefore + 2);
        assertThat(requests).extracting(e -> e.get("aggregateId").asString())
                .containsExactly(queue.get(0).toString(), queue.get(1).toString());
        var promoted = outboxEnvelopes("registration.promoted.v1");
        assertThat(promoted).hasSize(2);
        for (var e : promoted) {
            ContractValidators.assertValidEvent("registration.promoted.v1", e);
            assertThat(e.get("payload").get("status").asString()).isEqualTo("PENDING_PAYMENT");
        }
        for (var e : requests) {
            ContractValidators.assertValidEvent("payment.requested.v1", e);
            assertThat(e.get("correlationId").asString()).isEqualTo(correlation.toString());
        }
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'registration.confirmed.v1'").query(Long.class)
                .single()).isZero();
    }

    @Test
    void anIncreaseInAPaidActivityAfterTheWindowClosesPromotesNoOne() {
        var activity = UUID.randomUUID();
        var closesAt = inDays(1);
        var queue = paidFullWithQueue(activity, closesAt, 2);
        clock.set(closesAt.plus(1, java.time.temporal.ChronoUnit.MINUTES));

        update(activity, 2, activityPayload(activity, 3, "50.00", hoursAgo(1), closesAt, true), UUID.randomUUID());

        assertThat(queue(activity)).containsExactlyElementsOf(queue);
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(capacity(activity)).isEqualTo(3);
        assertThat(promotedCount()).isZero();
    }

    @Test
    void anIncreaseWithAnEmptyQueueOnlyUpdatesTheCapacity() {
        var activity = UUID.randomUUID();
        fullWithQueue(activity, 0);

        update(activity, 2, 4);

        assertThat(capacity(activity)).isEqualTo(4);
        assertThat(reserved(activity)).isEqualTo(1);
        assertThat(promotedCount()).isZero();
    }

    @Test
    void aRepeatedOrOutdatedEventDoesNotPromoteAgain() {
        var activity = UUID.randomUUID();
        var queue = fullWithQueue(activity, 3);
        var messageId = UUID.randomUUID();
        publishCoreEvent(messageId, "activity.updated.v1", activity.toString(), 2, payload(activity, 2, true),
                UUID.randomUUID());
        awaitReplicaVersion(activity, 2);
        assertThat(promotedCount()).isEqualTo(1L);

        publishCoreEvent(messageId, "activity.updated.v1", activity.toString(), 2, payload(activity, 2, true),
                UUID.randomUUID());
        publishCoreEvent("activity.updated.v1", activity.toString(), 2, payload(activity, 4, true));
        publishCoreEvent("activity.updated.v1", activity.toString(), 3, payload(activity, 2, true));
        awaitReplicaVersion(activity, 3);

        assertThat(promotedCount()).isEqualTo(1L);
        assertThat(queue(activity)).containsExactly(queue.get(1), queue.get(2));
        assertThat(capacity(activity)).isEqualTo(2);
    }

    @Test
    void afterAReductionBelowOccupancyACancellationPromotesOnlyWhenASeatIsLeft() {
        var activity = UUID.randomUUID();
        publishActivity("activity.published.v1", activity, 3, "0.00", hoursAgo(1), inDays(1), 1, true);
        var a = registered(Participants.token(0), activity, "CONFIRMED");
        var b = registered(Participants.token(1), activity, "CONFIRMED");
        registered(Participants.token(2), activity, "CONFIRMED");
        var waiting = registered(Participants.token(3), activity, "WAITLISTED");
        update(activity, 2, 2);
        assertThat(capacity(activity)).isEqualTo(3);

        cancel(Participants.token(0), a);

        assertThat(capacity(activity)).isEqualTo(2);
        assertThat(reserved(activity)).isEqualTo(2);
        assertThat(status(waiting)).isEqualTo("WAITLISTED");

        cancel(Participants.token(1), b);

        assertThat(status(waiting)).isEqualTo("CONFIRMED");
        assertThat(capacity(activity)).isEqualTo(2);
        assertThat(reserved(activity)).isEqualTo(2);
    }

    @Test
    void disablingTheWaitlistKeepsTheQueueAndStillPromotes() {
        var activity = UUID.randomUUID();
        var queue = fullWithQueue(activity, 2);
        update(activity, 2, payload(activity, 1, false), UUID.randomUUID());
        assertThat(queue(activity)).containsExactly(queue.get(0), queue.get(1));

        update(activity, 3, payload(activity, 2, false), UUID.randomUUID());

        assertThat(status(queue.get(0))).isEqualTo("CONFIRMED");
        assertThat(queue(activity)).containsExactly(queue.get(1));
        var res = call("POST", "/api/registrations", Participants.token(5), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-" + UUID.randomUUID());
        assertThat(res.status()).isEqualTo(409);
        assertThat(res.json().get("type").asString()).endsWith("/activity-full");
    }

    @Test
    void afterTheActivityStartsAnIncreaseOnlyUpdatesTheCapacity() {
        var activity = UUID.randomUUID();
        var queue = fullWithQueue(activity, 1);
        var started = new LinkedHashMap<>(activityPayload(activity, 3, "0.00", hoursAgo(4), hoursAgo(3), true));
        started.put("startsAt", hoursAgo(2).toString());
        started.put("endsAt", hoursAgo(1).toString());

        update(activity, 2, started, UUID.randomUUID());

        assertThat(capacity(activity)).isEqualTo(3);
        assertThat(queue(activity)).containsExactly(queue.get(0));
        assertThat(promotedCount()).isZero();
    }

    @Test
    void anEventWithAnInvalidCorrelationIdGoesToTheDlqWithoutPromoting() {
        var activity = UUID.randomUUID();
        var queue = fullWithQueue(activity, 1);
        var envelope = new LinkedHashMap<String, Object>();
        var messageId = UUID.randomUUID().toString();
        envelope.put("messageId", messageId);
        envelope.put("type", "activity.updated.v1");
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("correlationId", "nao-e-uuid");
        envelope.put("aggregateId", activity.toString());
        envelope.put("aggregateVersion", 2);
        envelope.put("payload", payload(activity, 3, true));
        rabbit.send("core.events", "activity.updated.v1", MessageBuilder.withBody(JSON.writeValueAsBytes(envelope))
                .setContentType("application/json").setMessageId(messageId).build());

        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> rabbit.receive(DLQ) != null);

        assertThat(capacity(activity)).isEqualTo(1);
        assertThat(queue(activity)).containsExactly(queue.get(0));
        assertThat(promotedCount()).isZero();
    }

    @Test
    void aFailureInTheMiddleOfThePromotionUndoesEverythingAndTheRedeliveryPromotesOnce() {
        var activity = UUID.randomUUID();
        var queue = fullWithQueue(activity, 3);
        doCallRealMethod().doThrow(new IllegalStateException("falha injetada")).doCallRealMethod().when(outbox)
                .write(eq("registration.promoted.v1"), any(), anyLong(), any());

        update(activity, 2, 3);

        assertThat(promotedCount()).isEqualTo(2L);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE type = 'registration.confirmed.v1' AND aggregate_version = 3")
                .query(Long.class).single()).isEqualTo(2L);
        assertThat(status(queue.get(0))).isEqualTo("CONFIRMED");
        assertThat(status(queue.get(1))).isEqualTo("CONFIRMED");
        assertThat(queue(activity)).containsExactly(queue.get(2));
        assertThat(reserved(activity)).isEqualTo(3);
        assertThat(jdbc.sql("SELECT count(*) FROM processed_events").query(Long.class).single()).isEqualTo(2L);
    }

    @Test
    void aPriceChangeAfterTheQueueExistsPromotesToPendingPaymentWithTheCurrentPrice() {
        var activity = UUID.randomUUID();
        var queue = fullWithQueue(activity, 1);
        var paid = new LinkedHashMap<>(payload(activity, 1, true));
        paid.put("price", "10.00");
        update(activity, 2, paid, UUID.randomUUID());
        assertThat(status(queue.get(0))).isEqualTo("WAITLISTED");

        var confirmed = jdbc.sql("SELECT id FROM registration WHERE activity_id = ? AND status = 'CONFIRMED'")
                .param(activity).query(UUID.class).single();
        cancel(token("participant"), confirmed);

        assertThat(status(queue.get(0))).isEqualTo("PENDING_PAYMENT");
        var request = outboxEnvelopes("payment.requested.v1");
        assertThat(request).hasSize(1);
        assertThat(request.get(0).get("payload").get("amount").asString()).isEqualTo("10.00");
    }
}
