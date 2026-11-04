package eventhub.registrations.registration;

import java.time.Instant;
import java.util.UUID;

/** A inscrição como o contrato HTTP a mostra. */
public record Registration(UUID id, UUID activityId, RegistrationStatus status, Instant createdAt) {
}
