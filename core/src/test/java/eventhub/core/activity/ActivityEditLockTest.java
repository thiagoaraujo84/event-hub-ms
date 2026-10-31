package eventhub.core.activity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class ActivityEditLockTest {

    private static final Instant OPENS = Instant.parse("2027-01-01T00:00:00Z");
    private static final Instant S = Instant.parse("2027-03-11T10:00:00Z");

    private static Activity current(ActivityStatus status) {
        return new Activity(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "T", S, S.plusSeconds(3600), "10.00", 5,
                OPENS, S.minusSeconds(3600), false, status, null);
    }

    private static ActivityEditPolicy at(Instant now) {
        return new ActivityEditPolicy(Clock.fixed(now, ZoneOffset.UTC));
    }

    private static ActivityInput same(Activity a) {
        return new ActivityInput(a.title(), a.startsAt(), a.endsAt(), a.price(), a.capacity(), a.registrationOpensAt(),
                a.registrationClosesAt(), a.waitlistEnabled());
    }

    @Test
    void draftIsAlwaysEditable() {
        var a = current(ActivityStatus.DRAFT);
        var in = new ActivityInput("Novo", a.startsAt(), a.endsAt(), "99.00", 1, a.registrationOpensAt(), a.registrationClosesAt(), true);
        assertThat(at(OPENS.plusSeconds(10)).lockedFieldsChanged(a, in)).isEmpty();
    }

    @Test
    void publishedBeforeOpeningIsEditable() {
        var a = current(ActivityStatus.PUBLISHED);
        var in = new ActivityInput("Novo", a.startsAt(), a.endsAt(), "99.00", 1, a.registrationOpensAt(), a.registrationClosesAt(), true);
        assertThat(at(OPENS.minusSeconds(1)).lockedFieldsChanged(a, in)).isEmpty();
    }

    @Test
    void publishedAfterOpeningOnlyCapacityAndClosingEditable() {
        var a = current(ActivityStatus.PUBLISHED);
        var allowed = new ActivityInput(a.title(), a.startsAt(), a.endsAt(), a.price(), 99, a.registrationOpensAt(),
                a.registrationClosesAt().minusSeconds(60), a.waitlistEnabled());
        assertThat(at(OPENS).lockedFieldsChanged(a, allowed)).isEmpty();
        assertThat(at(OPENS).lockedFieldsChanged(a, same(a))).isEmpty();

        var mixed = new ActivityInput("Outro", a.startsAt(), a.endsAt(), "11.00", 99, a.registrationOpensAt(),
                a.registrationClosesAt(), true);
        assertThat(at(OPENS).lockedFieldsChanged(a, mixed)).containsExactlyInAnyOrder("title", "price", "waitlistEnabled");
    }

    @Test
    void sameInstantInOtherRepresentationIsNotAChange() {
        var a = current(ActivityStatus.PUBLISHED);
        var in = new ActivityInput(a.title(), Instant.parse("2027-03-11T07:00:00-03:00"), a.endsAt(), "10.00",
                a.capacity(), a.registrationOpensAt(), a.registrationClosesAt(), false);
        assertThat(at(OPENS).lockedFieldsChanged(a, in)).isEmpty();
    }

    @Test
    void timesAndOpeningAreLocked() {
        var a = current(ActivityStatus.PUBLISHED);
        var in = new ActivityInput(a.title(), a.startsAt().plusSeconds(1), a.endsAt().plusSeconds(1), a.price(), a.capacity(),
                a.registrationOpensAt().plusSeconds(1), a.registrationClosesAt(), false);
        assertThat(at(OPENS.plusSeconds(5)).lockedFieldsChanged(a, in))
                .containsExactlyInAnyOrder("startsAt", "endsAt", "registrationOpensAt");
    }
}
