package eventhub.payments.profile;

/**
 * O cadastro do pagador lido do Keycloak para criar o cliente no Asaas (FR-015). Vive só em memória, no escopo da
 * criação; o `toString` não mostra nenhum campo, para nunca ir parar num log.
 */
public record PayerProfile(String name, String cpfCnpj, String postalCode, String address, String addressNumber,
                           String province) {

    @Override
    public String toString() {
        return "PayerProfile[dados omitidos]";
    }
}
