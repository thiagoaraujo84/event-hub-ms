package eventhub.core.event;

import java.time.Instant;
import java.util.UUID;

public record Event(UUID eventId, UUID organizationId, String title, String description, Instant startsAt,
                    Instant endsAt, EventStatus status, Instant publishedAt) {
}
