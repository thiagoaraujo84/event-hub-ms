package eventhub.registrations.registration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Regras da reserva paga usadas na criação e na promoção (FR-002, FR-003, FR-011): o prazo e o pedido de cobrança.
 * `payment.requested.v1` não é mudança de estado: leva a versão do evento de estado que o acompanha (R13).
 */
public final class PaidReservation {

    private PaidReservation() {
    }

    /** `expiresAt = min(agora + REGISTRATION_TTL, registrationClosesAt)` (RN08). */
    public static Instant deadline(Instant now, Duration ttl, Instant registrationClosesAt) {
        var byTtl = now.plus(ttl);
        return byTtl.isBefore(registrationClosesAt) ? byTtl : registrationClosesAt;
    }

    public static Map<String, Object> paymentRequested(UUID registrationId, UUID participantId, BigDecimal price,
                                                       Instant expiresAt) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", registrationId.toString());
        payload.put("participantId", participantId.toString());
        payload.put("amount", price.setScale(2, RoundingMode.UNNECESSARY).toPlainString());
        payload.put("expiresAt", expiresAt.toString());
        return payload;
    }
}
