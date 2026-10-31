package eventhub.core.activity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class ActivityValidationTest {

    private static final Instant EV_START = Instant.parse("2027-03-10T09:00:00Z");
    private static final Instant EV_END = Instant.parse("2027-03-12T18:00:00Z");
    private static final Instant S = Instant.parse("2027-03-11T10:00:00Z");

    private static ActivityInput ok() {
        return new ActivityInput("T", S, S.plusSeconds(3600), "10.00", 5, S.minusSeconds(86400 * 30), S.minusSeconds(3600), false);
    }

    private List<String> fields(ActivityInput in) {
        return ActivityValidator.validate(in, EV_START, EV_END).stream().map(e -> e.field()).toList();
    }

    @Test
    void validHasNoErrors() {
        assertThat(fields(ok())).isEmpty();
    }

    @Test
    void endNotAfterStart() {
        var in = new ActivityInput("T", S, S, "10.00", 5, S.minusSeconds(86400), S.minusSeconds(60), false);
        assertThat(fields(in)).containsExactly("endsAt");
    }

    @Test
    void capacityPriceTitle() {
        var o = ok();
        assertThat(fields(new ActivityInput("T", o.startsAt(), o.endsAt(), "10.00", 0, o.registrationOpensAt(), o.registrationClosesAt(), false)))
                .containsExactly("capacity");
        assertThat(fields(new ActivityInput("T", o.startsAt(), o.endsAt(), "-1.00", 5, o.registrationOpensAt(), o.registrationClosesAt(), false)))
                .containsExactly("price");
        assertThat(fields(new ActivityInput("T", o.startsAt(), o.endsAt(), "10", 5, o.registrationOpensAt(), o.registrationClosesAt(), false)))
                .containsExactly("price");
        assertThat(fields(new ActivityInput("", o.startsAt(), o.endsAt(), "0.00", 5, o.registrationOpensAt(), o.registrationClosesAt(), false)))
                .containsExactly("title");
        assertThat(fields(new ActivityInput("x".repeat(201), o.startsAt(), o.endsAt(), "0.00", 5, o.registrationOpensAt(), o.registrationClosesAt(), false)))
                .containsExactly("title");
    }

    @Test
    void registrationWindow() {
        var o = ok();
        assertThat(fields(new ActivityInput("T", o.startsAt(), o.endsAt(), "1.00", 5, null, o.registrationClosesAt(), false)))
                .containsExactly("registrationOpensAt");
        assertThat(fields(new ActivityInput("T", o.startsAt(), o.endsAt(), "1.00", 5, o.registrationClosesAt(), o.registrationOpensAt(), false)))
                .containsExactly("registrationClosesAt");
        assertThat(fields(new ActivityInput("T", o.startsAt(), o.endsAt(), "1.00", 5, o.registrationOpensAt(), o.startsAt().plusSeconds(1), false)))
                .containsExactly("registrationClosesAt");
    }

    @Test
    void outsideEventPeriod() {
        var o = ok();
        var early = EV_START.minusSeconds(60);
        assertThat(fields(new ActivityInput("T", early, early.plusSeconds(60), "1.00", 5, early.minusSeconds(100), early.minusSeconds(10), false)))
                .containsExactly("startsAt");
        assertThat(fields(new ActivityInput("T", o.startsAt(), EV_END.plusSeconds(1), "1.00", 5, o.registrationOpensAt(), o.registrationClosesAt(), false)))
                .containsExactly("endsAt");
    }
}
