package eventhub.payments.profile;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * Lê o cadastro do participante na Admin API do Keycloak, com o token de client credentials da service account
 * somente leitura `payments-service` (R10). O token é obtido e renovado pelo cliente OAuth2 do Spring Security. Uma
 * falha sobe só com o status HTTP: o corpo do Keycloak pode repetir dados do usuário.
 */
@Component
public class PayerProfiles {

    private static final String REGISTRATION = "payments-service";

    private final OAuth2AuthorizedClientManager clients;
    private final RestClient rest;

    PayerProfiles(ClientRegistrationRepository registrations, OAuth2AuthorizedClientService authorizedClients,
                  @Value("${eventhub.keycloak.admin-url}") String adminUrl) {
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder().clientCredentials().build());
        this.clients = manager;
        this.rest = RestClient.builder().baseUrl(adminUrl)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                    throw new IllegalStateException("Keycloak respondeu " + response.getStatusCode().value()
                            + " ao ler o cadastro");
                })
                .build();
    }

    public PayerProfile load(UUID participantId) {
        var client = clients.authorize(OAuth2AuthorizeRequest.withClientRegistrationId(REGISTRATION)
                .principal(REGISTRATION).build());
        if (client == null) {
            throw new IllegalStateException("Sem token da service account " + REGISTRATION);
        }
        var user = rest.get().uri("/users/{id}", participantId)
                .header("Authorization", "Bearer " + client.getAccessToken().getTokenValue())
                .retrieve().body(JsonNode.class);
        var attributes = user.path("attributes");
        var name = (user.path("firstName").asString("") + " " + user.path("lastName").asString("")).trim();
        return new PayerProfile(name, first(attributes, "cpfCnpj"), first(attributes, "postalCode"),
                first(attributes, "address"), first(attributes, "addressNumber"), first(attributes, "province"));
    }

    private static String first(JsonNode attributes, String name) {
        var values = attributes.path(name);
        return values.isArray() && !values.isEmpty() ? values.get(0).asString() : null;
    }
}
