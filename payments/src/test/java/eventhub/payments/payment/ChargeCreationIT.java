package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.payments.support.IntegrationTestBase;

/** US2, T03: `payment.requested.v1` vira uma cobrança única no provedor, sem tocar a inscrição. */
@ExtendWith(OutputCaptureExtension.class)
class ChargeCreationIT extends IntegrationTestBase {

    private tools.jackson.databind.JsonNode charge(UUID registrationId) {
        for (var p : STUB.state().path("payments")) {
            if (p.path("externalReference").asString().equals(registrationId.toString())) {
                return p;
            }
        }
        return null;
    }

    private long chargesFor(UUID registrationId) {
        var count = 0L;
        for (var p : STUB.state().path("payments")) {
            if (p.path("externalReference").asString().equals(registrationId.toString())) {
                count++;
            }
        }
        return count;
    }

    /** T03; também evidência de T22 (RN08): o vencimento é a data de `expiresAt` em São Paulo, não em UTC. */
    @Test
    void aRequestBecomesAChargeWithTheRegistrationAsReferenceAndTheDeadlineDateInSaoPaulo() {
        // 22h30 em Brasília (01h30 UTC do dia seguinte): o vencimento é o dia de Brasília
        clock.set(Instant.parse("2026-11-14T01:00:00Z"));
        var registration = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        requestPayment(registration, "50.00", Instant.parse("2026-11-14T01:30:00Z"), correlation);

        var payment = awaitPaymentStatus(registration, "CHARGE_CREATED");

        assertThat(payment.asaasPaymentId()).startsWith("pay_");
        assertThat(payment.invoiceUrl()).isNotBlank();
        assertThat(payment.amount()).isEqualByComparingTo("50.00");
        assertThat(payment.participantId()).isEqualTo(PARTICIPANT);
        assertThat(payment.correlationId()).isEqualTo(correlation);
        assertThat(payment.version()).isEqualTo(2);
        var charge = charge(registration);
        assertThat(charge.path("billingType").asString()).isEqualTo("UNDEFINED");
        assertThat(charge.path("value").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(charge.path("dueDate").asString()).isEqualTo("2026-11-13");
        assertThat(charge.path("id").asString()).isEqualTo(payment.asaasPaymentId());
        assertThat(outboxEnvelopes("payment.approved.v1")).as("criar a cobrança não aprova nada").isEmpty();
    }

    @Test
    void aRepeatedMessageOrASecondRequestForTheSameRegistrationKeepsOnePaymentAndOneCharge() {
        var registration = UUID.randomUUID();
        var messageId = UUID.randomUUID();
        requestPayment(messageId, registration, PARTICIPANT, "50.00", inMinutes(15), UUID.randomUUID());
        requestPayment(messageId, registration, PARTICIPANT, "50.00", inMinutes(15), UUID.randomUUID());
        awaitPaymentStatus(registration, "CHARGE_CREATED");
        var second = requestPayment(UUID.randomUUID(), registration, PARTICIPANT, "50.00", inMinutes(15),
                UUID.randomUUID());
        awaitProcessed(second);

        assertThat(jdbc.sql("SELECT count(*) FROM payment WHERE registration_id = ?").param(registration)
                .query(Long.class).single()).isEqualTo(1L);
        assertThat(chargesFor(registration)).isEqualTo(1);
        assertThat(STUB.requests("POST /v3/payments")).isEqualTo(1);
    }

    @Test
    void anInterruptedCreationIsRetriedAndReusesTheChargeAlreadyCreated() {
        var registration = UUID.randomUUID();
        STUB.failNextAfterEffect("POST /v3/payments", 500);
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

        var payment = awaitPaymentStatus(registration, "CHARGE_CREATED");

        assertThat(chargesFor(registration)).isEqualTo(1);
        assertThat(payment.asaasPaymentId()).isEqualTo(charge(registration).path("id").asString());
        assertThat(rabbit.receive(dlq())).isNull();
    }

    @Test
    void aRequestProcessedAfterTheDeadlineCreatesNothingAndIsNotRetried(CapturedOutput output) {
        var registration = UUID.randomUUID();
        var expiresAt = inMinutes(15);
        clock.set(expiresAt.plusSeconds(1));
        var messageId = requestPayment(registration, "50.00", expiresAt, UUID.randomUUID());

        awaitProcessed(messageId);

        assertThat(payment(registration).orElseThrow().status()).isEqualTo("PENDING_CREATION");
        assertThat(STUB.requests("GET /v3")).isZero();
        assertThat(STUB.requests("POST /v3")).isZero();
        assertThat(output.getAll()).contains("charge_skipped_expired").contains(registration.toString());
        assertThat(rabbit.receive(dlq(), 1000)).isNull();
    }

    @Test
    void aProviderThatKeepsFailingEndsFailedWithNothingHalfDone(CapturedOutput output) {
        // S5 (FR-013): o esgotamento por indisponibilidade vira FAILED + payment.rejected.v1, não DLQ
        var registration = UUID.randomUUID();
        for (int i = 0; i < 4; i++) {
            STUB.failNext("GET /v3/customers", 500);
        }
        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

        awaitPaymentStatus(registration, "FAILED");

        assertThat(STUB.requests("POST /v3")).as("nada pela metade: nenhum cliente nem cobrança").isZero();
        assertThat(rabbit.receive(dlq(), 1000)).isNull();
        assertThat(output.getAll()).doesNotContain("stub_failure");
        assertThat(outboxEnvelopes("payment.rejected.v1").toString()).doesNotContain("stub_failure");
    }

    @Test
    void anUnknownParticipantInKeycloakFailsAtOnceWithoutCallingTheProvider(CapturedOutput output) {
        // S5 (FR-014): usuário inexistente é cadastro incompleto, sem retry
        var registration = UUID.randomUUID();
        var unknownParticipant = UUID.randomUUID();
        requestPayment(UUID.randomUUID(), registration, unknownParticipant, "50.00", inMinutes(15), UUID.randomUUID());

        awaitPaymentStatus(registration, "FAILED");

        assertThat(STUB.requests("POST /v3")).isZero();
        assertThat(output.getAll()).doesNotContain("User not found");
    }
}
