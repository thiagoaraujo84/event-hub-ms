package eventhub.core.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class EventValidationTest {

    private static final Instant T0 = Instant.parse("2027-01-10T10:00:00Z");

    private java.util.List<String> fields(EventInput in) {
        return EventValidator.validate(in).stream().map(e -> e.field()).toList();
    }

    @Test
    void validInputHasNoErrors() {
        assertThat(fields(new EventInput("t", "d", T0, T0.plusSeconds(60)))).isEmpty();
    }

    @Test
    void endNotAfterStartIsError() {
        assertThat(fields(new EventInput("t", "d", T0, T0))).containsExactly("endsAt");
        assertThat(fields(new EventInput("t", "d", T0, T0.minusSeconds(1)))).containsExactly("endsAt");
    }

    @Test
    void titleAndDescriptionBounds() {
        assertThat(fields(new EventInput("", "d", T0, T0.plusSeconds(1)))).containsExactly("title");
        assertThat(fields(new EventInput("x".repeat(201), "d", T0, T0.plusSeconds(1)))).containsExactly("title");
        assertThat(fields(new EventInput("t", " ", T0, T0.plusSeconds(1)))).containsExactly("description");
        assertThat(fields(new EventInput("t", "x".repeat(5001), T0, T0.plusSeconds(1)))).containsExactly("description");
        assertThat(fields(new EventInput("x".repeat(200), "x".repeat(5000), T0, T0.plusSeconds(1)))).isEmpty();
    }

    @Test
    void missingFieldsAreErrors() {
        assertThat(fields(new EventInput(null, null, null, null)))
                .containsExactlyInAnyOrder("title", "description", "startsAt", "endsAt");
    }
}
