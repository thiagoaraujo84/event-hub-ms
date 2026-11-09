package eventhub.registrations.web;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Respostas de erro no formato RFC 9457, com os tipos do OpenAPI. Nunca expõe pilha, SQL ou nomes de tabela.
 * ponytail: cópia do Núcleo; extrair para um módulo `common/` quando Pagamentos (S4) precisar do mesmo código.
 */
@Component
@RestControllerAdvice
public class ProblemDetailHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailHandler.class);
    private static final MediaType PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON;
    private static final String BASE = "https://eventhub.local/problems/";

    private final JsonMapper json;

    ProblemDetailHandler(JsonMapper json) {
        this.json = json;
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record Body(String type, String title, int status, String detail, String instance,
                       List<ProblemException.FieldError> errors) {
    }

    private static ResponseEntity<Body> body(HttpStatus status, String type, String detail, String instance,
                                              List<ProblemException.FieldError> errors) {
        return ResponseEntity.status(status).contentType(PROBLEM_JSON)
                .body(new Body(BASE + type, status.getReasonPhrase(), status.value(), detail, instance,
                        errors == null || errors.isEmpty() ? null : errors));
    }

    /** Entry point de 401 do resource server. */
    public void unauthorized(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
            throws IOException {
        write(request, response, HttpStatus.UNAUTHORIZED, "unauthorized", "Autenticação necessária ou token inválido");
    }

    /** Access denied handler de 403 do Spring Security. */
    public void forbidden(HttpServletRequest request, HttpServletResponse response, AccessDeniedException ex)
            throws IOException {
        write(request, response, HttpStatus.FORBIDDEN, "forbidden", "Acesso negado");
    }

    private void write(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String type,
                       String detail) throws IOException {
        logWarn(request, status);
        response.setStatus(status.value());
        response.setContentType(PROBLEM_JSON.toString());
        response.getWriter().write(json.writeValueAsString(
                new Body(BASE + type, status.getReasonPhrase(), status.value(), detail, request.getRequestURI(), null)));
    }

    @ExceptionHandler(ProblemException.class)
    ResponseEntity<Body> problem(ProblemException ex, HttpServletRequest request) {
        if (ex.status() == HttpStatus.UNAUTHORIZED || ex.status() == HttpStatus.FORBIDDEN
                || ex.status() == HttpStatus.UNPROCESSABLE_CONTENT) {
            logWarn(request, ex.status());
        }
        return body(ex.status(), ex.type(), ex.getMessage(), request.getRequestURI(), ex.errors());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            tools.jackson.core.JacksonException.class})
    ResponseEntity<Body> unreadable(Exception ex, HttpServletRequest request) {
        return body(HttpStatus.BAD_REQUEST, "validation", "Corpo ou parâmetro inválido", request.getRequestURI(), null);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<Body> mediaType(HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        return body(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported-media-type",
                "Content-Type deve ser application/json", request.getRequestURI(), null);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<Body> noResource(HttpServletRequest request) {
        return body(HttpStatus.NOT_FOUND, "not-found", "Recurso não encontrado", request.getRequestURI(), null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<Body> methodNotAllowed(HttpServletRequest request) {
        return body(HttpStatus.METHOD_NOT_ALLOWED, "method-not-allowed", "Método não suportado",
                request.getRequestURI(), null);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Body> accessDenied(HttpServletRequest request) {
        logWarn(request, HttpStatus.FORBIDDEN);
        return body(HttpStatus.FORBIDDEN, "forbidden", "Acesso negado", request.getRequestURI(), null);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Body> unexpected(Exception ex, HttpServletRequest request) {
        log.error("Erro inesperado em {} {}", request.getMethod(), request.getRequestURI(), ex);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "internal-error", "Erro interno", request.getRequestURI(), null);
    }

    /** WARN sem corpo, token, Authorization nem Idempotency-Key (FR-028); o correlationId vem do MDC. */
    private static void logWarn(HttpServletRequest request, HttpStatus status) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var sub = auth != null && auth.getPrincipal() instanceof Jwt jwt ? uuidOrNull(jwt.getSubject()) : null;
        log.warn("Requisição recusada: sub={} rota={} {} status={}", sub, request.getMethod(),
                request.getRequestURI(), status.value());
    }

    /** Só um UUID vai para o log; um `sub` malformado é texto que o log não deve repetir (FR-024). */
    private static String uuidOrNull(String value) {
        try {
            return value == null ? null : UUID.fromString(value).toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
