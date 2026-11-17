package eventhub.payments.profile;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import eventhub.payments.payment.ProfileIncompleteException;
import eventhub.payments.payment.ProviderUnavailableException;

/**
 * Lê o cadastro do participante na Admin API do Keycloak, com o token de client credentials da service account
 * somente leitura `payments-service` (R10). O token é obtido e renovado pelo cliente OAuth2 do Spring Security. Uma
 * falha sobe só com o status HTTP: o corpo do Keycloak pode repetir dados do usuário. O pedido do token e a leitura têm
 * timeouts explícitos: um Keycloak travado não pode prender o consumidor único. Usuário inexistente é cadastro
 * incompleto; 5xx e 429 são indisponibilidade; os demais erros seguem retry e DLQ (FR-013 e FR-014 da S5).
 */
@Component
public class PayerProfiles {

    private static final String REGISTRATION = "payments-service";

    private final OAuth2AuthorizedClientManager clients;
    private final RestClient rest;

    PayerProfiles(ClientRegistrationRepository registrations, OAuth2AuthorizedClientService authorizedClients,
                  @Value("${eventhub.keycloak.admin-url}") String adminUrl,
                  @Value("${eventhub.keycloak.connect-timeout:5s}") Duration connectTimeout,
                  @Value("${eventhub.keycloak.read-timeout:10s}") Duration readTimeout) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(connectTimeout).build());
        factory.setReadTimeout(readTimeout);
        // a configuração padrão do cliente de token do Spring Security, com a fábrica que tem os timeouts
        var tokens = new RestClientClientCredentialsTokenResponseClient();
        tokens.setRestClient(RestClient.builder()
                .requestFactory(factory)
                .messageConverters(converters -> {
                    converters.clear();
                    converters.add(new FormHttpMessageConverter());
                    converters.add(new OAuth2AccessTokenResponseHttpMessageConverter());
                })
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build());
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(c -> c.accessTokenResponseClient(tokens)).build());
        this.clients = manager;
        this.rest = RestClient.builder().baseUrl(adminUrl)
                .requestFactory(factory)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                    var status = response.getStatusCode().value();
                    if (status == 404) {
                        throw new ProfileIncompleteException("participante inexistente no Keycloak");
                    }
                    if (status >= 500 || status == 429) {
                        throw new ProviderUnavailableException("Keycloak respondeu " + status + " ao ler o cadastro", null);
                    }
                    throw new IllegalStateException("Keycloak respondeu " + status + " ao ler o cadastro");
                })
                .build();
    }

    public PayerProfile load(UUID participantId) {
        var client = authorize();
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

    /**
     * Token da service account. Falha de conexão ou tempo esgotado chega aqui com a `ResourceAccessException` como
     * causa e é indisponibilidade (`ChargeFailure.unavailable`); erro do servidor de tokens também. Credencial errada
     * (`invalid_client`) não é: segue retry e DLQ (FR-013 da S5).
     */
    private OAuth2AuthorizedClient authorize() {
        try {
            return clients.authorize(OAuth2AuthorizeRequest.withClientRegistrationId(REGISTRATION)
                    .principal(REGISTRATION).build());
        } catch (OAuth2AuthorizationException e) {
            var code = e.getError().getErrorCode();
            if ("server_error".equals(code) || "temporarily_unavailable".equals(code)) {
                throw new ProviderUnavailableException("servidor de tokens indisponível (" + code + ")", e);
            }
            throw e;
        }
    }

    private static String first(JsonNode attributes, String name) {
        var values = attributes.path(name);
        return values.isArray() && !values.isEmpty() ? values.get(0).asString() : null;
    }
}
