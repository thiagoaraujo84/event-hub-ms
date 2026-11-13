package eventhub.core.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import eventhub.common.web.ProblemException;

/**
 * Idempotency-Key das criações (FR-001, FR-006). Chamado só depois da autorização, dentro da transação
 * da criação. ponytail: sem expiração, job de limpeza se a tabela crescer.
 */
@Service
public class IdempotencyService {

    public record Replay(UUID resourceId, String responseBody) {
    }

    private static final Pattern VALID_KEY = Pattern.compile("^[\\x21-\\x7E]{1,100}$");

    private final IdempotencyKeyRepository repository;
    private final JsonMapper json;
    private final JsonMapper canonical = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    IdempotencyService(IdempotencyKeyRepository repository, JsonMapper json) {
        this.repository = repository;
        this.json = json;
    }

    /**
     * @return vazio se a criação deve prosseguir (chave ausente ou reservada agora); a resposta original se for repetição
     * @throws ProblemException 400 se a chave é inválida; 422 se a chave já foi usada com outro pedido
     */
    public Optional<Replay> begin(UUID userId, String key, String method, String path, String body, UUID newResourceId) {
        if (key == null) {
            return Optional.empty();
        }
        if (!VALID_KEY.matcher(key).matches()) {
            throw ProblemException.validation(List.of(new ProblemException.FieldError(
                    "Idempotency-Key", "Deve ter de 1 a 100 caracteres ASCII imprimíveis, sem espaço")));
        }
        var hash = hash(method, path, body);
        if (repository.reserve(userId, key, hash, newResourceId)) {
            return Optional.empty();
        }
        var stored = repository.find(userId, key);
        if (!stored.requestHash().equals(hash)) {
            throw new ProblemException(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reuse",
                    "Idempotency-Key já usada com outro pedido");
        }
        return Optional.of(new Replay(stored.resourceId(), stored.responseBody()));
    }

    /** Guarda o corpo do 201 na mesma transação, para repeti-lo nas chamadas seguintes. */
    public void complete(UUID userId, String key, String responseBody) {
        repository.storeResponse(userId, key, responseBody);
    }

    private String hash(String method, String path, String body) {
        try {
            var normalized = canonical.writeValueAsString(json.readValue(body, Object.class));
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest((method + " " + path + " " + normalized).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
