package eventhub.payments.asaas;

import java.net.URI;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Recusa a inicialização com o Asaas de produção ou com um token de webhook fraco (FR-032): o protótipo só fala com o
 * Sandbox ou com o stub, e o token do webhook é o único segredo da única rota sem JWT.
 */
@Component
public final class AsaasProductionGuard {

    static final String PRODUCTION_HOST = "api.asaas.com";
    static final int MIN_TOKEN_LENGTH = 32;

    AsaasProductionGuard(@Value("${eventhub.asaas.base-url}") String baseUrl,
                         @Value("${eventhub.asaas.webhook-token}") String webhookToken) {
        check(baseUrl, webhookToken);
    }

    static void check(String baseUrl, String webhookToken) {
        var host = URI.create(baseUrl.trim()).getHost();
        if (host != null && host.toLowerCase(Locale.ROOT).equals(PRODUCTION_HOST)) {
            throw new IllegalStateException("ASAAS_BASE_URL aponta para o Asaas de produção; use o Sandbox ou o stub");
        }
        if (webhookToken == null || webhookToken.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalStateException("ASAAS_WEBHOOK_TOKEN precisa ter ao menos " + MIN_TOKEN_LENGTH + " caracteres");
        }
    }
}
