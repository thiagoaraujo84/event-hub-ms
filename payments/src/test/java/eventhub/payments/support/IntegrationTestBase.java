package eventhub.payments.support;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import dasniko.testcontainers.keycloak.KeycloakContainer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import eventhub.asaasstub.AsaasStub;

/**
 * Base dos testes de integração de Pagamentos: PostgreSQL, RabbitMQ e Keycloak reais em contêiner, com o realm versionado
 * (service account `payments-service`) e o broker provisionado por `infra/rabbitmq/provision.sh`. A aplicação conecta
 * ao broker com o usuário restrito `payments`; o teste publica e lê com a credencial de administração. O stub do Asaas
 * roda no processo, numa porta livre, e Pagamentos fala HTTP de verdade com ele (research R12).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(IntegrationTestBase.TestClock.class)
public abstract class IntegrationTestBase {

    public static final String SEED_PASSWORD = "test-seed-password";
    public static final String REALM = "eventhub";
    public static final String API_KEY = "test-asaas-api-key";
    public static final String WEBHOOK_TOKEN = "test-webhook-token-with-at-least-32-chars";
    public static final String PAYMENTS_CLIENT_SECRET = "test-payments-secret";
    public static final String BROKER_PASSWORD = "test-payments-broker";
    /** O participante de seed (`participant@eventhub.local`), com cadastro completo no realm. */
    public static final UUID PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    protected static final String TEST_CLIENT = "it-client";

    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.1-management")
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/rabbitmq/provision.sh"), "/provision.sh");
    protected static final KeycloakContainer KEYCLOAK = new KeycloakContainer("quay.io/keycloak/keycloak:26.5.2")
            .withRealmImportFile("eventhub-realm.json")
            .withEnv("PUBLIC_PORT", "8080")
            .withEnv("NOTIFICATIONS_CLIENT_SECRET", "test-notifications-secret")
            .withEnv("PAYMENTS_CLIENT_SECRET", PAYMENTS_CLIENT_SECRET)
            .withEnv("SEED_USER_PASSWORD", SEED_PASSWORD);

    protected static final JsonMapper JSON = JsonMapper.builder().build();
    protected static final AsaasStub STUB;
    /** Publica e lê com a credencial de administração, nunca com a da aplicação. */
    protected static final RabbitTemplate ADMIN_RABBIT;
    protected static final RabbitAdmin ADMIN_AMQP;
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Map<String, CachedToken> TOKENS = new ConcurrentHashMap<>();

    private record CachedToken(String value, Instant expiresAt) {
    }

    static {
        POSTGRES.start();
        RABBIT.start();
        KEYCLOAK.start();
        try {
            provisionBroker(RABBIT);
            STUB = AsaasStub.start(0, API_KEY, "http://localhost:1/unset", WEBHOOK_TOKEN);
            adminPost("/admin/realms/" + REALM + "/clients", """
                    {"clientId":"%s","publicClient":true,"directAccessGrantsEnabled":true,"standardFlowEnabled":false}
                    """.formatted(TEST_CLIENT));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        var admin = new CachingConnectionFactory(RABBIT.getHost(), RABBIT.getAmqpPort());
        admin.setUsername(RABBIT.getAdminUsername());
        admin.setPassword(RABBIT.getAdminPassword());
        ADMIN_RABBIT = new RabbitTemplate(admin);
        ADMIN_AMQP = new RabbitAdmin(admin);
    }

    /** Roda o provisionamento versionado no contêiner (usuários por serviço, permissões e exchanges, R17). */
    static void provisionBroker(RabbitMQContainer rabbit) throws IOException, InterruptedException {
        var result = rabbit.execInContainer("sh", "-c",
                "RABBITMQ_USER=%s RABBITMQ_PASSWORD=%s CORE_RABBITMQ_PASSWORD=test-core-broker "
                        .formatted(rabbit.getAdminUsername(), rabbit.getAdminPassword())
                        + "REGISTRATIONS_RABBITMQ_PASSWORD=test-registrations-broker NOTIFICATIONS_RABBITMQ_PASSWORD=test-notifications-broker PAYMENTS_RABBITMQ_PASSWORD="
                        + BROKER_PASSWORD + " sh /provision.sh");
        if (result.getExitCode() != 0) {
            throw new IllegalStateException("provision.sh: " + result.getStdout() + result.getStderr());
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", () -> "payments");
        registry.add("spring.rabbitmq.password", () -> BROKER_PASSWORD);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> realmUrl(REALM) + "/protocol/openid-connect/certs");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> realmUrl(REALM));
        registry.add("spring.security.oauth2.client.registration.payments-service.client-secret",
                () -> PAYMENTS_CLIENT_SECRET);
        registry.add("spring.security.oauth2.client.provider.keycloak.token-uri",
                () -> realmUrl(REALM) + "/protocol/openid-connect/token");
        registry.add("eventhub.keycloak.admin-url",
                () -> KEYCLOAK.getAuthServerUrl().replaceAll("/$", "") + "/admin/realms/" + REALM);
        registry.add("eventhub.asaas.base-url", STUB::baseUrl);
        registry.add("eventhub.asaas.api-key", () -> API_KEY);
        registry.add("eventhub.asaas.webhook-token", () -> WEBHOOK_TOKEN);
    }

    /** O relógio da aplicação nos testes: o do sistema, até um teste fixar um instante. */
    @TestConfiguration
    static class TestClock {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected MutableClock clock;

    /** Template e admin do teste, com a credencial de administração (filas de inspeção, DLQ). */
    protected final RabbitTemplate rabbit = ADMIN_RABBIT;
    protected final AmqpAdmin admin = ADMIN_AMQP;

    @BeforeEach
    void resetState() {
        clock.reset();
        STUB.reset();
        STUB.setWebhookUrl("http://localhost:" + port + "/api/webhooks/asaas");
        jdbc.sql("DELETE FROM payment").update();
        jdbc.sql("DELETE FROM asaas_customer").update();
        jdbc.sql("DELETE FROM webhook_event").update();
        jdbc.sql("DELETE FROM processed_events").update();
        jdbc.sql("DELETE FROM outbox").update();
        drain(dlq());
    }

    // ---- mensagens ----

    protected static String dlq() {
        return "payments.registrations.dlq";
    }

    protected static void drain(String queue) {
        while (ADMIN_RABBIT.receive(queue) != null) {
            // limpa para não vazar entre testes
        }
    }

    /**
     * Publica um evento de Inscrições em `registrations.events` com o envelope do ADR-008, depois de validá-lo contra o
     * schema versionado (FR-027, lado do consumidor). Devolve o `messageId`.
     */
    protected UUID publishRegistrationEvent(UUID messageId, String type, String aggregateId, long version,
                                            Map<String, Object> payload, UUID correlationId) {
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("messageId", messageId.toString());
        envelope.put("type", type);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("correlationId", correlationId.toString());
        envelope.put("aggregateId", aggregateId);
        envelope.put("aggregateVersion", version);
        envelope.put("payload", payload);
        var json = JSON.valueToTree(envelope);
        ContractValidators.assertValidEvent(type, (JsonNode) json);
        ADMIN_RABBIT.send("registrations.events", type, MessageBuilder
                .withBody(JSON.writeValueAsBytes(json))
                .setMessageId(messageId.toString())
                .setContentType("application/json")
                .build());
        return messageId;
    }

    /** `payment.requested.v1` para uma inscrição nova do participante de seed. */
    protected UUID requestPayment(UUID registrationId, String amount, Instant expiresAt, UUID correlationId) {
        return requestPayment(UUID.randomUUID(), registrationId, PARTICIPANT, amount, expiresAt, correlationId);
    }

    protected UUID requestPayment(UUID messageId, UUID registrationId, UUID participantId, String amount,
                                  Instant expiresAt, UUID correlationId) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", registrationId.toString());
        payload.put("participantId", participantId.toString());
        payload.put("amount", amount);
        payload.put("expiresAt", expiresAt.toString());
        return publishRegistrationEvent(messageId, "payment.requested.v1", registrationId.toString(), 1, payload,
                correlationId);
    }

    protected UUID cancelRegistration(UUID registrationId, UUID participantId, UUID correlationId) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", registrationId.toString());
        payload.put("activityId", UUID.randomUUID().toString());
        payload.put("participantId", participantId.toString());
        payload.put("reason", "PARTICIPANT_REQUEST");
        return publishRegistrationEvent(UUID.randomUUID(), "registration.cancelled.v1", registrationId.toString(), 2,
                payload, correlationId);
    }

    protected UUID expireRegistration(UUID registrationId, UUID participantId, UUID correlationId) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("registrationId", registrationId.toString());
        payload.put("activityId", UUID.randomUUID().toString());
        payload.put("participantId", participantId.toString());
        return publishRegistrationEvent(UUID.randomUUID(), "registration.expired.v1", registrationId.toString(), 2,
                payload, correlationId);
    }

    protected static Instant inMinutes(int minutes) {
        return Instant.now().plus(minutes, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);
    }

    protected Message awaitDlq() {
        var holder = new Message[1];
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> {
            holder[0] = ADMIN_RABBIT.receive(dlq());
            return holder[0] != null;
        });
        return holder[0];
    }

    /** Espera a mensagem sair da fila principal e do retry (consumida ou na DLQ). */
    protected void awaitProcessed(UUID messageId) {
        Awaitility.await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> jdbc.sql("SELECT count(*) FROM processed_events WHERE message_id = ?").param(messageId)
                        .query(Long.class).single() == 1L);
    }

    // ---- estado ----

    protected record PaymentRow(UUID id, UUID registrationId, UUID participantId, BigDecimal amount, Instant expiresAt,
                                String status, String asaasPaymentId, String invoiceUrl, long version,
                                UUID correlationId) {
    }

    protected java.util.Optional<PaymentRow> payment(UUID registrationId) {
        return jdbc.sql("""
                SELECT id, registration_id, participant_id, amount, expires_at, status, asaas_payment_id, invoice_url,
                       version, correlation_id
                FROM payment WHERE registration_id = ?
                """).param(registrationId)
                .query((rs, n) -> new PaymentRow(rs.getObject("id", UUID.class), rs.getObject("registration_id", UUID.class),
                        rs.getObject("participant_id", UUID.class), rs.getBigDecimal("amount"),
                        rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant(),
                        rs.getString("status"), rs.getString("asaas_payment_id"), rs.getString("invoice_url"),
                        rs.getLong("version"), rs.getObject("correlation_id", UUID.class)))
                .optional();
    }

    /**
     * Uma cobrança criada no stub (por HTTP, como Pagamentos faria) e o pagamento CHARGE_CREATED dela, sem passar pelo
     * consumo: base dos testes do webhook.
     */
    protected PaymentRow chargeCreated(String amount) {
        var registration = UUID.randomUUID();
        try {
            var res = HTTP.send(HttpRequest.newBuilder(URI.create(STUB.baseUrl() + "/payments"))
                    .header("access_token", API_KEY).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"customer":"cus_x","billingType":"UNDEFINED","value":%s,"dueDate":"2026-12-01",
                             "externalReference":"%s"}""".formatted(amount, registration)))
                    .build(), HttpResponse.BodyHandlers.ofString());
            var charge = JSON.readTree(res.body());
            jdbc.sql("""
                    INSERT INTO payment (id, registration_id, participant_id, amount, expires_at, status, asaas_payment_id,
                        invoice_url, version, correlation_id)
                    VALUES (?, ?, ?, CAST(? AS numeric), now() + interval '15 minutes', 'CHARGE_CREATED', ?, ?, 2, ?)
                    """).params(UUID.randomUUID(), registration, PARTICIPANT, amount, charge.path("id").asString(),
                    charge.path("invoiceUrl").asString(), UUID.randomUUID()).update();
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return payment(registration).orElseThrow();
    }

    protected PaymentRow awaitPaymentStatus(UUID registrationId, String status) {
        Awaitility.await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> payment(registrationId).map(p -> p.status().equals(status)).orElse(false));
        return payment(registrationId).orElseThrow();
    }

    /** Envelopes (ADR-008) das linhas da outbox de um tipo, na ordem de inserção. */
    protected List<JsonNode> outboxEnvelopes(String type) {
        return jdbc.sql("SELECT message_id, type, occurred_at, correlation_id, aggregate_id, aggregate_version,"
                        + " payload::text AS payload FROM outbox WHERE type = ? ORDER BY id")
                .param(type)
                .query((rs, n) -> JSON.readTree("""
                        {"messageId":"%s","type":"%s","occurredAt":"%s","correlationId":"%s","aggregateId":"%s",
                         "aggregateVersion":%d,"payload":%s}""".formatted(rs.getString("message_id"),
                        rs.getString("type"), rs.getTimestamp("occurred_at").toInstant(), rs.getString("correlation_id"),
                        rs.getString("aggregate_id"), rs.getLong("aggregate_version"), rs.getString("payload"))))
                .list();
    }

    /** Enfileira N linhas pendentes de teste, sem tocar o broker. */
    protected void insertPendingOutbox(int count, String type) {
        for (int i = 0; i < count; i++) {
            jdbc.sql("INSERT INTO outbox (message_id, type, aggregate_id, aggregate_version, payload, correlation_id, occurred_at)"
                    + " VALUES (?, ?, ?, 1, '{\"eventId\":\"x\"}'::jsonb, ?, now())")
                    .params(UUID.randomUUID(), type, UUID.randomUUID().toString(), UUID.randomUUID()).update();
        }
    }

    // ---- HTTP ----

    public record Response(int status, String body, java.net.http.HttpHeaders headers) {
        public JsonNode json() {
            return JSON.readTree(body);
        }

        public String header(String name) {
            return headers.firstValue(name).orElse(null);
        }

        public String contentType() {
            return header("Content-Type");
        }
    }

    protected Response call(String method, String path, String token, String body, String... headers) {
        try {
            var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(60));
            if (token != null) {
                b.header("Authorization", "Bearer " + token);
            }
            var hdrs = new HashMap<String, String>();
            for (int i = 0; i < headers.length; i += 2) {
                hdrs.put(headers[i], headers[i + 1]);
            }
            if (body != null && !hdrs.containsKey("Content-Type")) {
                hdrs.put("Content-Type", "application/json");
            }
            hdrs.forEach(b::header);
            b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            var res = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(res.statusCode(), res.body(), res.headers());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Webhook com o token configurado. */
    protected Response webhook(String body) {
        return call("POST", "/api/webhooks/asaas", null, body, "asaas-access-token", WEBHOOK_TOKEN);
    }

    protected static String webhookEvent(String eventId, String type, String asaasPaymentId) {
        return """
                {"id":"%s","event":"%s","dateCreated":"2026-11-13 10:00:00",
                 "payment":{"id":"%s","object":"payment","status":"CONFIRMED"}}
                """.formatted(eventId, type, asaasPaymentId);
    }

    // ---- Keycloak ----

    protected static String realmUrl(String realm) {
        return KEYCLOAK.getAuthServerUrl().replaceAll("/$", "") + "/realms/" + realm;
    }

    /** Token real do usuário de seed (ex.: "participant"), renovado pelo `exp` (o realm emite tokens de 5 min). */
    protected static String token(String user) {
        return TOKENS.compute(user, (u, cached) -> cached != null && Instant.now().isBefore(cached.expiresAt().minusSeconds(30))
                ? cached : cache(fetchToken(REALM, TEST_CLIENT, u + "@eventhub.local", SEED_PASSWORD))).value();
    }

    private static CachedToken cache(String token) {
        var claims = JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
        return new CachedToken(token, Instant.ofEpochSecond(claims.get("exp").asLong()));
    }

    protected static String fetchToken(String realm, String clientId, String username, String password) {
        try {
            var form = form(Map.of("grant_type", "password", "client_id", clientId,
                    "username", username, "password", password));
            var req = HttpRequest.newBuilder(URI.create(realmUrl(realm) + "/protocol/openid-connect/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build();
            var res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                throw new IllegalStateException("token " + username + ": " + res.statusCode() + " " + res.body());
            }
            return JSON.readTree(res.body()).get("access_token").asString();
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String adminToken() throws IOException, InterruptedException {
        var form = form(Map.of("grant_type", "password", "client_id", "admin-cli",
                "username", KEYCLOAK.getAdminUsername(), "password", KEYCLOAK.getAdminPassword()));
        var req = HttpRequest.newBuilder(URI.create(
                        KEYCLOAK.getAuthServerUrl().replaceAll("/$", "") + "/realms/master/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        return JSON.readTree(HTTP.send(req, HttpResponse.BodyHandlers.ofString()).body()).get("access_token").asString();
    }

    protected static void adminPost(String path, String json) throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(URI.create(KEYCLOAK.getAuthServerUrl().replaceAll("/$", "") + path))
                .header("Authorization", "Bearer " + adminToken())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        var res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) {
            throw new IllegalStateException(path + ": " + res.statusCode() + " " + res.body());
        }
    }

    /** Cria outro realm com um usuário e cliente de teste, para provar a rejeição de tokens de outro emissor. */
    protected static String tokenFromOtherRealm() throws IOException, InterruptedException {
        try {
            adminPost("/admin/realms", """
                    {"realm":"other","enabled":true,
                     "clients":[{"clientId":"%s","publicClient":true,"directAccessGrantsEnabled":true}],
                     "users":[{"username":"intruder","enabled":true,"email":"i@x.test","emailVerified":true,
                       "firstName":"I","lastName":"I",
                       "credentials":[{"type":"password","value":"pw","temporary":false}]}]}
                    """.formatted(TEST_CLIENT));
        } catch (IllegalStateException alreadyExists) {
            // criado por um teste anterior
        }
        return fetchToken("other", TEST_CLIENT, "intruder", "pw");
    }

    private static String form(Map<String, String> fields) {
        var sb = new StringBuilder();
        fields.forEach((k, v) -> {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(v, StandardCharsets.UTF_8));
        });
        return sb.toString();
    }
}
