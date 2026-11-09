package eventhub.core.activity;

import java.time.Instant;
import java.util.UUID;

public record Activity(UUID activityId, UUID eventId, UUID organizationId, String title, Instant startsAt, Instant endsAt,
                       String price, int capacity, Instant registrationOpensAt, Instant registrationClosesAt,
                       boolean waitlistEnabled, ActivityStatus status, Instant publishedAt) {
}
