package eventhub.registrations.registration;

/** Estados da inscrição (PRD §8.1); a partir da S5, todos são produzidos. */
public enum RegistrationStatus {
    WAITLISTED, PENDING_PAYMENT, CONFIRMED, PAYMENT_REJECTED, EXPIRED, CANCELLED
}
