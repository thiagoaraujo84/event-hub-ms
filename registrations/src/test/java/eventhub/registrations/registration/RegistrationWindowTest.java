package eventhub.registrations.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import eventhub.registrations.registration.RegistrationWindow.State;

class RegistrationWindowTest {

    private static final Instant OPENS = Instant.parse("2026-11-02T10:00:00Z");
    private static final Instant CLOSES = Instant.parse("2026-11-03T10:00:00Z");

    @Test
    void theWindowIsClosedOnTheRightAndOpenOnTheLeft() {
        assertThat(RegistrationWindow.at(OPENS.minusNanos(1), OPENS, CLOSES)).isEqualTo(State.NOT_OPEN);
        assertThat(RegistrationWindow.at(OPENS, OPENS, CLOSES)).isEqualTo(State.OPEN);
        assertThat(RegistrationWindow.at(CLOSES.minusNanos(1), OPENS, CLOSES)).isEqualTo(State.OPEN);
        assertThat(RegistrationWindow.at(CLOSES, OPENS, CLOSES)).isEqualTo(State.CLOSED);
        assertThat(RegistrationWindow.at(CLOSES.plusSeconds(1), OPENS, CLOSES)).isEqualTo(State.CLOSED);
    }
}
