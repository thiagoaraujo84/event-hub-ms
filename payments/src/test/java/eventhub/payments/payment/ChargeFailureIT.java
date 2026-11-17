package eventhub.payments.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import eventhub.payments.support.ContractValidators;
import eventhub.payments.support.IntegrationTestBase;

/**
 * US3, T17 (FR-012, FR-013, FR-015): indisponibilidade do provedor é repetida e, esgotadas as tentativas, vira FAILED
 * com `payment.rejected.v1` (PROVIDER_UNAVAILABLE), sem DLQ; erro de configuração continua indo à DLQ.
 */
@ExtendWith(OutputCaptureExtension.class)
class ChargeFailureIT extends IntegrationTestBase {

    /** A primeira entrega e as três novas tentativas do teste (retry-delays de três valores). */
    private static final int ATTEMPTS = 4;

    @AfterEach
    void drainDlq() {
        drain(dlq());
    }

    private void failAllAttempts(String route, int status) {
        for (int i = 0; i < ATTEMPTS; i++) {
            STUB.failNext(route, status);
        }
    }

    private void assertFailedAsUnavailable(UUID registration, UUID correlation, CapturedOutput output) {
        var payment = awaitPaymentStatus(registration, "FAILED");
        assertThat(jdbc.sql("SELECT failure_reason FROM payment WHERE registration_id = ?").param(registration)
                .query(String.class).single()).isEqualTo("PROVIDER_UNAVAILABLE");
        var rejected = outboxEnvelopes("payment.rejected.v1");
        assertThat(rejected).hasSize(1);
        ContractValidators.assertValidEvent("payment.rejected.v1", rejected.get(0));
        assertThat(rejected.get(0).get("payload").get("reason").asString()).isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(rejected.get(0).get("aggregateId").asString()).isEqualTo(payment.id().toString());
        assertThat(rejected.get(0).get("correlationId").asString()).isEqualTo(correlation.toString());
        assertThat(rabbit.receive(dlq(), 1000)).as("o esgotamento não vai à DLQ").isNull();
        assertThat(STUB.requests("POST /v3/payments")).isZero();
        assertThat(output.getAll()).doesNotContain("stub_failure");
    }

    @Test
    void aProviderErrorInEveryAttemptEndsFailedWithoutTheDlq(CapturedOutput output) {
        var registration = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        failAllAttempts("GET /v3/customers", 500);

        var messageId = requestPayment(registration, "50.00", inMinutes(15), correlation);

        assertFailedAsUnavailable(registration, correlation, output);
        awaitProcessed(messageId);
    }

    @Test
    void tooManyRequestsCountsAsUnavailability(CapturedOutput output) {
        var registration = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        failAllAttempts("GET /v3/customers", 429);

        requestPayment(registration, "50.00", inMinutes(15), correlation);

        assertFailedAsUnavailable(registration, correlation, output);
    }

    @Test
    void aProviderThatTimesOutInEveryAttemptEndsFailed(CapturedOutput output) {
        var registration = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        for (int i = 0; i < ATTEMPTS; i++) {
            STUB.delayNext("GET /v3/customers", Duration.ofSeconds(4));
        }

        requestPayment(registration, "50.00", inMinutes(15), correlation);

        assertFailedAsUnavailable(registration, correlation, output);
    }

    @Test
    void aProviderThatRecoversBeforeTheLastAttemptCreatesOneCharge() {
        var registration = UUID.randomUUID();
        STUB.failNext("GET /v3/customers", 500);
        STUB.failNext("GET /v3/customers", 503);

        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

        awaitPaymentStatus(registration, "CHARGE_CREATED");
        assertThat(STUB.requests("POST /v3/payments")).isEqualTo(1);
        assertThat(outboxEnvelopes("payment.rejected.v1")).isEmpty();
    }

    @Test
    void aConfigurationErrorStillGoesToTheDlq() {
        var registration = UUID.randomUUID();
        failAllAttempts("GET /v3/customers", 401);

        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());

        awaitDlq();
        assertThat(payment(registration)).isEmpty();
        assertThat(outboxEnvelopes("payment.rejected.v1")).isEmpty();
    }

    @Test
    void aCancellationDuringTheRetriesWinsWithoutFailure() {
        var registration = UUID.randomUUID();
        failAllAttempts("GET /v3/customers", 500);

        requestPayment(registration, "50.00", inMinutes(15), UUID.randomUUID());
        cancelRegistration(registration, PARTICIPANT, UUID.randomUUID());

        awaitPaymentStatus(registration, "CANCELLED");
        org.awaitility.Awaitility.await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5))
                .until(() -> "CANCELLED".equals(payment(registration).orElseThrow().status()));
        assertThat(outboxEnvelopes("payment.rejected.v1")).isEmpty();
        assertThat(rabbit.receive(dlq(), 500)).isNull();
    }
}
