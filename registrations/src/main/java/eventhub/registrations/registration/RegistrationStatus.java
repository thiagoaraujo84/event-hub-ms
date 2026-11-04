package eventhub.registrations.registration;

/** Estados da inscrição (PRD §8.1). A S2 só produz CONFIRMED; os demais entram com as specs seguintes. */
public enum RegistrationStatus {
    WAITLISTED, PENDING_PAYMENT, CONFIRMED, PAYMENT_REJECTED, EXPIRED, CANCELLED
}
