package eventhub.core.activity;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

/** Trava de edição (FR-008): publicada e com inscrições abertas, só `capacity` e `registrationClosesAt` mudam. */
@Component
class ActivityEditPolicy {

    private final Clock clock;

    ActivityEditPolicy(Clock clock) {
        this.clock = clock;
    }

    /** Campos travados que o pedido altera; vazio se a edição é permitida. */
    List<String> lockedFieldsChanged(Activity current, ActivityInput in) {
        if (current.status() != ActivityStatus.PUBLISHED || clock.instant().isBefore(current.registrationOpensAt())) {
            return List.of();
        }
        var changed = new ArrayList<String>();
        if (!current.title().equals(in.title())) {
            changed.add("title");
        }
        if (!current.startsAt().equals(in.startsAt())) {
            changed.add("startsAt");
        }
        if (!current.endsAt().equals(in.endsAt())) {
            changed.add("endsAt");
        }
        if (new BigDecimal(current.price()).compareTo(new BigDecimal(in.price())) != 0) {
            changed.add("price");
        }
        if (!current.registrationOpensAt().equals(in.registrationOpensAt())) {
            changed.add("registrationOpensAt");
        }
        if (current.waitlistEnabled() != in.waitlistEnabled()) {
            changed.add("waitlistEnabled");
        }
        return changed;
    }
}
