package eventhub.payments.payment;

/** Estados do pagamento (PRD §8.2); a partir da S5, todos são produzidos. */
public enum PaymentStatus {
    PENDING_CREATION, CHARGE_CREATED, APPROVED, REJECTED, EXPIRED, FAILED, CANCELLED
}
