package eventhub.payments.payment;

import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import eventhub.common.web.ProblemException;
import eventhub.payments.web.CurrentUser;

/** FR-020; FR-019 da S5: o dono consulta o pagamento da própria inscrição; alheio e desconhecido são o mesmo 404. */
@RestController
class PaymentController {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PaymentView(UUID registrationId, PaymentStatus status, String amount, Instant expiresAt, String invoiceUrl,
                       String reason) {
    }

    private static final java.util.Set<PaymentStatus> WITH_REASON = java.util.Set.of(PaymentStatus.REJECTED,
            PaymentStatus.EXPIRED, PaymentStatus.FAILED);

    private final PaymentRepository payments;

    PaymentController(PaymentRepository payments) {
        this.payments = payments;
    }

    @GetMapping("/api/registrations/{registrationId}/payment")
    PaymentView get(@PathVariable UUID registrationId, Authentication authentication) {
        var payment = payments.findForOwner(registrationId, CurrentUser.from(authentication).id())
                .orElseThrow(ProblemException::notFound);
        // o link só vale com a cobrança no provedor: nunca depois de removida, nem na aprovação tardia (S5)
        var withLink = (payment.status() == PaymentStatus.CHARGE_CREATED || payment.status() == PaymentStatus.APPROVED)
                && payment.chargeRemovedAt() == null;
        return new PaymentView(payment.registrationId(), payment.status(),
                payment.amount() == null ? null : payment.amount().setScale(2, RoundingMode.UNNECESSARY).toPlainString(),
                payment.expiresAt(), withLink ? payment.invoiceUrl() : null,
                WITH_REASON.contains(payment.status()) ? payment.failureReason() : null);
    }
}
