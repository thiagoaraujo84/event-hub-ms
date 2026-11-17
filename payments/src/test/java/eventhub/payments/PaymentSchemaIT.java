package eventhub.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import eventhub.payments.support.IntegrationTestBase;

/** data-model, Pagamentos: as regras que o banco garante sozinho na migração V1. */
class PaymentSchemaIT extends IntegrationTestBase {

    private void insert(UUID registrationId, String status, String amount, boolean withExpiry, String asaasId,
                        String invoiceUrl) {
        jdbc.sql("""
                INSERT INTO payment (id, registration_id, participant_id, amount, expires_at, status, asaas_payment_id,
                    invoice_url, version, correlation_id)
                VALUES (?, ?, ?, CAST(? AS numeric), CASE WHEN ? THEN now() + interval '15 minutes' END, ?, ?, ?, 1, ?)
                """).params(UUID.randomUUID(), registrationId, PARTICIPANT, amount, withExpiry, status, asaasId,
                invoiceUrl, UUID.randomUUID()).update();
    }

    @Test
    void v1IsApplied() {
        assertThat(jdbc.sql("SELECT success FROM flyway_schema_history WHERE version = '1'")
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void onePaymentPerRegistration() {
        var registration = UUID.randomUUID();
        insert(registration, "PENDING_CREATION", "50.00", true, null, null);
        assertThatThrownBy(() -> insert(registration, "PENDING_CREATION", "50.00", true, null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void amountMustBePositiveAndStatusMustBeKnown() {
        assertThatThrownBy(() -> insert(UUID.randomUUID(), "PENDING_CREATION", "0.00", true, null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert(UUID.randomUUID(), "PAID", "50.00", true, null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void onlyACancelledPaymentMayLackAmountAndExpiry() {
        insert(UUID.randomUUID(), "CANCELLED", null, false, null, null);
        assertThatThrownBy(() -> insert(UUID.randomUUID(), "PENDING_CREATION", null, false, null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void createdAndApprovedNeedTheChargeAndTheInvoiceLink() {
        assertThatThrownBy(() -> insert(UUID.randomUUID(), "CHARGE_CREATED", "50.00", true, null, "http://i/1"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert(UUID.randomUUID(), "APPROVED", "50.00", true, "pay_1", null))
                .isInstanceOf(DataIntegrityViolationException.class);
        insert(UUID.randomUUID(), "CHARGE_CREATED", "50.00", true, "pay_2", "http://i/2");
    }

    @Test
    void aChargeBelongsToOnePayment() {
        insert(UUID.randomUUID(), "CHARGE_CREATED", "50.00", true, "pay_3", "http://i/3");
        assertThatThrownBy(() -> insert(UUID.randomUUID(), "CHARGE_CREATED", "50.00", true, "pay_3", "http://i/3"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void webhookResultIsAKnownValue() {
        jdbc.sql("INSERT INTO webhook_event (event_id, event_type, result) VALUES ('evt_1', 'PAYMENT_CONFIRMED', 'APPROVED')")
                .update();
        assertThatThrownBy(() -> jdbc.sql(
                "INSERT INTO webhook_event (event_id, event_type, result) VALUES ('evt_2', 'PAYMENT_CONFIRMED', 'MAYBE')")
                .update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anAsaasCustomerBelongsToOneParticipant() {
        jdbc.sql("INSERT INTO asaas_customer (participant_id, asaas_customer_id) VALUES (?, 'cus_1')")
                .param(UUID.randomUUID()).update();
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO asaas_customer (participant_id, asaas_customer_id) VALUES (?, 'cus_1')")
                .param(UUID.randomUUID()).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void v2IsApplied() {
        assertThat(jdbc.sql("SELECT success FROM flyway_schema_history WHERE version = '2'")
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void rejectedExpiredAndFailedNeedAKnownReason() {
        var registration = UUID.randomUUID();
        insert(registration, "PENDING_CREATION", "50.00", true, null, null);
        assertThatThrownBy(() -> jdbc.sql("UPDATE payment SET status = 'FAILED' WHERE registration_id = ?")
                .params(registration).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("payment_failure_reason_ck");
        assertThatThrownBy(() -> jdbc.sql(
                "UPDATE payment SET status = 'FAILED', failure_reason = 'OTHER' WHERE registration_id = ?")
                .params(registration).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.sql("UPDATE payment SET status = 'FAILED', failure_reason = 'PROVIDER_UNAVAILABLE' WHERE registration_id = ?")
                .params(registration).update();
    }

    @Test
    void theChargeRemovalIsRecordedAndEmptyByDefault() {
        var registration = UUID.randomUUID();
        insert(registration, "CHARGE_CREATED", "50.00", true, "pay_" + registration, "http://i/1");
        assertThat(jdbc.sql("SELECT charge_removed_at IS NULL FROM payment WHERE registration_id = ?")
                .params(registration).query(Boolean.class).single()).isTrue();
        jdbc.sql("UPDATE payment SET charge_removed_at = now() WHERE registration_id = ?").params(registration).update();
    }

    @Test
    void webhookResultsIncludeTheS5Outcomes() {
        for (var result : new String[] {"REJECTED", "EXPIRED", "NOT_APPLIED"}) {
            jdbc.sql("INSERT INTO webhook_event (event_id, event_type, result) VALUES (?, 'PAYMENT_OVERDUE', ?)")
                    .params("evt_" + UUID.randomUUID(), result).update();
        }
        assertThatThrownBy(() -> jdbc.sql(
                "INSERT INTO webhook_event (event_id, event_type, result) VALUES (?, 'PAYMENT_OVERDUE', 'WHATEVER')")
                .params("evt_" + UUID.randomUUID()).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
