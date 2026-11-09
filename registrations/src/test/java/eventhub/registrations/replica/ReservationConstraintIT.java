package eventhub.registrations.replica;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import eventhub.registrations.support.IntegrationTestBase;

/** Rede de segurança do ADR-007: o banco recusa ocupação negativa ou acima da capacidade. */
class ReservationConstraintIT extends IntegrationTestBase {

    private UUID activity;

    private void givenCapacity5() {
        activity = replicateActivity(5, "0.00");
    }

    @Test
    void reservedAboveTheCapacityIsRejectedByTheDatabase() {
        givenCapacity5();
        assertThatThrownBy(() -> jdbc.sql("UPDATE activity_capacity SET reserved = capacity + 1 WHERE activity_id = ?")
                .param(activity).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void negativeReservedIsRejectedByTheDatabase() {
        givenCapacity5();
        assertThatThrownBy(() -> jdbc.sql("UPDATE activity_capacity SET reserved = -1 WHERE activity_id = ?")
                .param(activity).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theConditionalReservationTouchesNothingWhenTheActivityIsFull() {
        givenCapacity5();
        jdbc.sql("UPDATE activity_capacity SET reserved = capacity WHERE activity_id = ?").param(activity).update();
        var touched = jdbc.sql("UPDATE activity_capacity SET reserved = reserved + 1 "
                + "WHERE activity_id = ? AND reserved < capacity").param(activity).update();
        assertThat(touched).isZero();
    }
}
