package eventhub.registrations.registration;

/** Estados da inscrição (PRD §8.1). A S3 produz WAITLISTED, CONFIRMED e CANCELLED; os demais entram com a S4 e a S5. */
public enum RegistrationStatus {
    WAITLISTED, PENDING_PAYMENT, CONFIRMED, PAYMENT_REJECTED, EXPIRED, CANCELLED
}
