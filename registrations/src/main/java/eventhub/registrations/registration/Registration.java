package eventhub.registrations.registration;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/** A inscrição como o contrato HTTP a mostra; `expiresAt` só existe em PENDING_PAYMENT (FR-004). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Registration(UUID id, UUID activityId, RegistrationStatus status, Instant createdAt, Instant expiresAt) {

    public Registration(UUID id, UUID activityId, RegistrationStatus status, Instant createdAt) {
        this(id, activityId, status, createdAt, null);
    }
}
