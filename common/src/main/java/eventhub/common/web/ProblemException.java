package eventhub.common.web;

import java.util.List;

import org.springframework.http.HttpStatus;

/**
 * Erro de domínio que vira um problema RFC 9457 com o tipo do OpenAPI.
 */
public class ProblemException extends RuntimeException {

    public record FieldError(String field, String message) {
    }

    private final HttpStatus status;
    private final String type;
    private final List<FieldError> errors;

    public ProblemException(HttpStatus status, String type, String detail, List<FieldError> errors) {
        super(detail);
        this.status = status;
        this.type = type;
        this.errors = errors;
    }

    public ProblemException(HttpStatus status, String type, String detail) {
        this(status, type, detail, List.of());
    }

    public static ProblemException validation(List<FieldError> errors) {
        return new ProblemException(HttpStatus.BAD_REQUEST, "validation", "Dados inválidos", errors);
    }

    public static ProblemException notFound() {
        return new ProblemException(HttpStatus.NOT_FOUND, "not-found", "Recurso não encontrado");
    }

    public static ProblemException unauthorized() {
        return new ProblemException(HttpStatus.UNAUTHORIZED, "unauthorized", "Autenticação necessária ou token inválido");
    }

    public static ProblemException forbidden() {
        return new ProblemException(HttpStatus.FORBIDDEN, "forbidden", "Acesso negado");
    }

    public HttpStatus status() {
        return status;
    }

    public String type() {
        return type;
    }

    public List<FieldError> errors() {
        return errors;
    }
}
