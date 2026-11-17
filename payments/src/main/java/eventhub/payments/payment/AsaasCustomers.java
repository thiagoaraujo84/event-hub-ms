package eventhub.payments.payment;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import eventhub.payments.asaas.AsaasClient;
import eventhub.payments.profile.PayerProfile;
import eventhub.payments.profile.PayerProfiles;

/**
 * Um cliente no Asaas por participante (FR-016, T26): usa o vínculo guardado; sem vínculo, procura no provedor pelo
 * participante como referência externa (uma tentativa anterior pode ter criado sem gravar o vínculo) e só então cria,
 * lendo o cadastro no Keycloak. Com um vínculo, o cadastro nem é lido.
 * ponytail: o consumidor único serializa os clientes do mesmo participante; bloqueio consultivo se a concorrência subir.
 */
@Component
class AsaasCustomers {

    private final JdbcClient jdbc;
    private final AsaasClient asaas;
    private final PayerProfiles profiles;

    AsaasCustomers(JdbcClient jdbc, AsaasClient asaas, PayerProfiles profiles) {
        this.jdbc = jdbc;
        this.asaas = asaas;
        this.profiles = profiles;
    }

    /** Nome e CPF/CNPJ são os campos que o Asaas exige; o endereço vai quando existe (RF07, FR-014 da S5). */
    private static PayerProfile usable(PayerProfile profile) {
        if (profile.name() == null || profile.name().isBlank() || profile.cpfCnpj() == null || profile.cpfCnpj().isBlank()) {
            throw new ProfileIncompleteException("cadastro sem nome ou sem CPF/CNPJ");
        }
        return profile;
    }

    String ensure(UUID participantId) {
        var linked = jdbc.sql("SELECT asaas_customer_id FROM asaas_customer WHERE participant_id = :p")
                .param("p", participantId).query(String.class).optional();
        if (linked.isPresent()) {
            return linked.get();
        }
        var customerId = asaas.findCustomer(participantId.toString())
                .orElseGet(() -> asaas.createCustomer(usable(profiles.load(participantId)), participantId));
        jdbc.sql("""
                INSERT INTO asaas_customer (participant_id, asaas_customer_id) VALUES (:p, :c)
                ON CONFLICT (participant_id) DO NOTHING
                """).param("p", participantId).param("c", customerId).update();
        return customerId;
    }
}
