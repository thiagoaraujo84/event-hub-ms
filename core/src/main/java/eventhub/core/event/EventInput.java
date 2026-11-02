package eventhub.core.event;

import java.time.Instant;

public record EventInput(String title, String description, Instant startsAt, Instant endsAt) {
}
