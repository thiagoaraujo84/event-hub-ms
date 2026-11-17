package eventhub.payments.payment;

/**
 * Indisponibilidade do Keycloak na criação da cobrança (falha de conexão, tempo esgotado, 5xx ou 429): repetida com
 * limite e, ao esgotar, FAILED com PROVIDER_UNAVAILABLE (FR-012, FR-013 da S5). Só status e código, nunca corpo.
 */
public class ProviderUnavailableException extends RuntimeException {

    public ProviderUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
