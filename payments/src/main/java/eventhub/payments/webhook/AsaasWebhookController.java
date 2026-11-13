package eventhub.payments.webhook;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import eventhub.common.web.ProblemException;
import eventhub.payments.asaas.AsaasException;

/**
 * Webhook do Asaas (FR-021 a FR-024; FR-007 a FR-011 da S5), a única rota sem JWT. O token é conferido em tempo constante antes de ler o corpo
 * (401 antes de 400). O corpo é lido como JSON seja qual for o `Content-Type`; campos desconhecidos são ignorados. Nada
 * do corpo, do token recebido ou da resposta do provedor vai para o log. Falha do provedor é 502 e falha interna é 500,
 * para o provedor reenviar.
 */
@RestController
class AsaasWebhookController {

    private static final Logger log = LoggerFactory.getLogger(AsaasWebhookController.class);
    private static final int MAX_EVENT_ID = 200;
    private static final int MAX_EVENT_TYPE = 100;

    private final byte[] token;
    private final JsonMapper json;
    private final WebhookProcessing processing;

    AsaasWebhookController(@Value("${eventhub.asaas.webhook-token}") String token, JsonMapper json,
                           WebhookProcessing processing) {
        this.token = token.getBytes(StandardCharsets.UTF_8);
        this.json = json;
        this.processing = processing;
    }

    @PostMapping("/api/webhooks/asaas")
    ResponseEntity<Void> receive(@RequestHeader(value = "asaas-access-token", required = false) String received,
                                 HttpServletRequest request) throws IOException {
        if (received == null || !MessageDigest.isEqual(token, received.getBytes(StandardCharsets.UTF_8))) {
            log.warn("webhook_unauthorized: token do webhook ausente ou diferente do configurado");
            throw ProblemException.unauthorized();
        }
        var event = parse(request.getInputStream().readAllBytes());
        try {
            processing.handle(event.id(), event.type(), event.chargeId());
        } catch (AsaasException | ResourceAccessException e) {
            log.error("webhook_provider_failure: consulta da cobrança no provedor falhou ({})", e.getClass().getSimpleName());
            throw new ProblemException(HttpStatus.BAD_GATEWAY, "provider-unavailable",
                    "Falha ao consultar a cobrança no provedor");
        }
        return ResponseEntity.ok().build();
    }

    private record Event(String id, String type, String chargeId) {
    }

    private Event parse(byte[] body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            throw malformed("não é JSON");
        }
        var id = text(root.path("id"));
        var type = text(root.path("event"));
        if (id == null || id.length() > MAX_EVENT_ID) {
            throw malformed("identificador do evento ausente ou longo demais");
        }
        if (type == null || type.length() > MAX_EVENT_TYPE) {
            throw malformed("tipo do evento ausente ou longo demais");
        }
        var chargeId = text(root.path("payment").path("id"));
        if (WebhookProcessing.CHARGE_EVENTS.contains(type) && chargeId == null) {
            throw malformed("identificador da cobrança ausente");
        }
        return new Event(id, type, chargeId);
    }

    private static String text(JsonNode node) {
        return node.isString() && !node.asString().isBlank() ? node.asString() : null;
    }

    private static ProblemException malformed(String reason) {
        log.warn("webhook_malformed: corpo do webhook ilegível ({})", reason);
        return new ProblemException(HttpStatus.BAD_REQUEST, "validation", "Corpo do webhook ilegível");
    }
}
