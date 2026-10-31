package eventhub.core.activity;

import java.time.Instant;

public record ActivityInput(String title, Instant startsAt, Instant endsAt, String price, Integer capacity,
                            Instant registrationOpensAt, Instant registrationClosesAt, Boolean waitlistEnabled) {
}
