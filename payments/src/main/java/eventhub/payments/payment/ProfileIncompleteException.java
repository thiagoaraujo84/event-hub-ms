package eventhub.payments.payment;

/**
 * Cadastro que não serve para a cobrança (sem nome ou CPF/CNPJ, usuário inexistente no Keycloak, ou dados recusados
 * pelo Asaas): falha definitiva, FAILED com PROFILE_INCOMPLETE sem novas tentativas (FR-014 da S5). Nunca leva os dados.
 */
public class ProfileIncompleteException extends RuntimeException {

    public ProfileIncompleteException(String message) {
        super(message);
    }
}
