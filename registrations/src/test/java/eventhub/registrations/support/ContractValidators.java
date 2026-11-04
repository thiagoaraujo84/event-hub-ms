package eventhub.registrations.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import tools.jackson.databind.JsonNode;

/** Valida payloads de eventos (JSON Schema) e respostas HTTP (OpenAPI) contra os contratos versionados. */
public final class ContractValidators {

    private static final Path ROOT = Path.of("..", "contracts");
    private static final SchemaRegistry SCHEMAS = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private static final OpenApiInteractionValidator OPENAPI = OpenApiInteractionValidator
            .createFor(ROOT.resolve("http").resolve("registrations.openapi.yaml").toAbsolutePath().normalize().toString())
            .build();

    private ContractValidators() {
    }

    /** Envelope completo (ADR-008) de um tipo de evento. */
    public static void assertValidEvent(String type, JsonNode envelope) {
        try {
            var schema = SCHEMAS.getSchema(Files.readString(ROOT.resolve("events").resolve(type + ".json")), InputFormat.JSON);
            var errors = schema.validate(envelope.toString(), InputFormat.JSON);
            assertThat(errors).as("contrato %s: %s", type, envelope).isEmpty();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code path} é a rota completa (ex.: /api/events/{id}); o prefixo /api é o servidor do OpenAPI. */
    public static void assertValidResponse(String method, String path, int status, String contentType, String body) {
        var apiPath = path.replaceFirst("^/api", "").replaceFirst("\\?.*$", "");
        var response = SimpleResponse.Builder.status(status);
        if (contentType != null) {
            response.withContentType(contentType);
        }
        if (body != null && !body.isEmpty()) {
            response.withBody(body);
        }
        var report = OPENAPI.validateResponse(apiPath, Request.Method.valueOf(method), response.build());
        assertThat(report.hasErrors()).as("OpenAPI %s %s -> %s: %s", method, path, status, report.getMessages()).isFalse();
    }
}
