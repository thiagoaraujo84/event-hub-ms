package eventhub.payments.asaas;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import eventhub.payments.payment.ProfileIncompleteException;
import eventhub.payments.profile.PayerProfile;

/**
 * Cliente HTTP do Asaas (R11): chave no cabeçalho `access_token`, timeouts explícitos e nenhum corpo em log. Uma resposta
 * de erro vira {@link AsaasException} só com o status e o código de erro do provedor: o corpo e a mensagem podem repetir
 * nome, CPF ou endereço enviados.
 */
@Component
public class AsaasClient {

    public record Charge(String id, String status, BigDecimal value, String invoiceUrl) {
    }

    private static final Pattern SAFE_CODE = Pattern.compile("[A-Za-z0-9_.-]{1,60}");

    private final RestClient rest;
    private final JsonMapper json;

    AsaasClient(JsonMapper json, @Value("${eventhub.asaas.base-url}") String baseUrl,
                @Value("${eventhub.asaas.api-key}") String apiKey,
                @Value("${eventhub.asaas.connect-timeout:5s}") Duration connectTimeout,
                @Value("${eventhub.asaas.read-timeout:10s}") Duration readTimeout) {
        this.json = json;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(connectTimeout).build());
        factory.setReadTimeout(readTimeout);
        this.rest = RestClient.builder().baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader("access_token", apiKey)
                .defaultHeader(HttpHeaders.USER_AGENT, "eventhub-payments")
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                    throw new AsaasException(response.getStatusCode().value(), errorCode(response.getBody().readAllBytes()));
                })
                .build();
    }

    public Optional<String> findCustomer(String externalReference) {
        var list = rest.get().uri("/customers?externalReference={ref}", externalReference).retrieve().body(JsonNode.class);
        var data = list.path("data");
        return data.isEmpty() ? Optional.empty() : Optional.of(data.get(0).path("id").asString());
    }

    /**
     * O participante (`sub`, pseudônimo) é a referência externa; o provedor não notifica o pagador (S6 notifica). Dados
     * recusados pelo provedor (400) são cadastro incompleto, sem nova tentativa (FR-014 da S5).
     */
    public String createCustomer(PayerProfile profile, UUID participantId) {
        try {
            return postCustomer(profile, participantId);
        } catch (AsaasException e) {
            if (e.status() == 400) {
                throw new ProfileIncompleteException("o Asaas recusou os dados do cliente: " + e.getMessage());
            }
            throw e;
        }
    }

    private String postCustomer(PayerProfile profile, UUID participantId) {
        var body = new LinkedHashMap<String, Object>();
        body.put("name", profile.name());
        body.put("cpfCnpj", profile.cpfCnpj());
        body.put("postalCode", profile.postalCode());
        body.put("address", profile.address());
        body.put("addressNumber", profile.addressNumber());
        body.put("province", profile.province());
        body.put("externalReference", participantId.toString());
        body.put("notificationDisabled", true);
        return rest.post().uri("/customers").body(body).retrieve().body(JsonNode.class).path("id").asString();
    }

    /** A cobrança não removida com a referência externa, se existe. */
    public Optional<Charge> findPayment(String externalReference) {
        var list = rest.get().uri("/payments?externalReference={ref}", externalReference).retrieve().body(JsonNode.class);
        for (var item : list.path("data")) {
            if (!item.path("deleted").asBoolean(false)) {
                return Optional.of(charge(item));
            }
        }
        return Optional.empty();
    }

    /** A cobrança pelo identificador; vazia se o provedor não a encontra (404). */
    public Optional<Charge> getPayment(String id) {
        try {
            return Optional.of(charge(rest.get().uri("/payments/{id}", id).retrieve().body(JsonNode.class)));
        } catch (AsaasException e) {
            if (e.status() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** Forma de pagamento escolhida pelo pagador na fatura; descrição sem dado pessoal. */
    public Charge createPayment(String customerId, BigDecimal value, LocalDate dueDate, UUID registrationId) {
        var body = new LinkedHashMap<String, Object>();
        body.put("customer", customerId);
        body.put("billingType", "UNDEFINED");
        body.put("value", value);
        body.put("dueDate", dueDate.toString());
        body.put("externalReference", registrationId.toString());
        body.put("description", "Inscrição EventHub " + registrationId);
        return charge(rest.post().uri("/payments").body(body).retrieve().body(JsonNode.class));
    }

    /** Remove a cobrança (não estorna); 404 é sucesso, porque ela já foi removida. */
    public void deletePayment(String id) {
        try {
            rest.delete().uri("/payments/{id}", id).retrieve().toBodilessEntity();
        } catch (AsaasException e) {
            if (e.status() != 404) {
                throw e;
            }
        }
    }

    private static Charge charge(JsonNode node) {
        var value = node.path("value");
        return new Charge(node.path("id").asString(), node.path("status").asString(null),
                value.isNumber() ? value.decimalValue() : null, node.path("invoiceUrl").asString(null));
    }

    private String errorCode(byte[] body) {
        try {
            var code = json.readTree(body).path("errors").path(0).path("code").asString("");
            return SAFE_CODE.matcher(code).matches() ? code : "";
        } catch (RuntimeException e) {
            return "";
        }
    }
}
