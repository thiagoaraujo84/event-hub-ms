package eventhub.payments.payment;

/** Estados do pagamento (PRD §8.2). A S4 produz PENDING_CREATION, CHARGE_CREATED, APPROVED e CANCELLED; os demais são da S5. */
public enum PaymentStatus {
    PENDING_CREATION, CHARGE_CREATED, APPROVED, REJECTED, EXPIRED, FAILED, CANCELLED
}
