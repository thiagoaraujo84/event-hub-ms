package eventhub.core.support;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dasniko.testcontainers.keycloak.KeycloakContainer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.core.AmqpAdmin;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base dos testes de integração: PostgreSQL, RabbitMQ e Keycloak reais em contêiner,
 * com o realm versionado importado e tokens reais por usuário de seed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class IntegrationTestBase {

    public static final String SEED_PASSWORD = "test-seed-password";
    public static final String REALM = "eventhub";
    private static final String TEST_CLIENT = "it-client";

    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.1-management")
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/rabbitmq/provision.sh"), "/provision.sh");
    /** Senha de teste do usuário `core` do broker; a aplicação conecta só com ele (FR-034). */
    public static final String BROKER_PASSWORD = "test-core-broker";
    /** Publica, lê e declara filas de inspeção com a credencial de administração, nunca com a da aplicação. */
    protected static final RabbitTemplate ADMIN_RABBIT;
    protected static final RabbitAdmin ADMIN_AMQP;
    protected static final KeycloakContainer KEYCLOAK = new KeycloakContainer("quay.io/keycloak/keycloak:26.5.2")
            .withRealmImportFile("eventhub-realm.json")
            .withEnv("PUBLIC_PORT", "8080")
            .withEnv("NOTIFICATIONS_CLIENT_SECRET", "test-notifications-secret")
            .withEnv("PAYMENTS_CLIENT_SECRET", "test-payments-secret")
            .withEnv("SEED_USER_PASSWORD", SEED_PASSWORD);

    protected static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Map<String, CachedToken> TOKENS = new ConcurrentHashMap<>();

    private record CachedToken(String value, Instant expiresAt) {
    }

    static {
        POSTGRES.start();
        RABBIT.start();
        KEYCLOAK.start();
        try {
            provisionBroker();
            createDirectAccessClient();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        var admin = new CachingConnectionFactory(RABBIT.getHost(), RABBIT.getAmqpPort());
        admin.setUsername(RABBIT.getAdminUsername());
        admin.setPassword(RABBIT.getAdminPassword());
        ADMIN_RABBIT = new RabbitTemplate(admin);
        ADMIN_AMQP = new RabbitAdmin(admin);
    }

    /** Roda o provisionamento versionado (`infra/rabbitmq/provision.sh`) no contêiner: usuários e exchanges (R17). */
    private static void provisionBroker() throws IOException, InterruptedException {
        var result = RABBIT.execInContainer("sh", "-c", ("RABBITMQ_USER=%s RABBITMQ_PASSWORD=%s "
                + "CORE_RABBITMQ_PASSWORD=test-core-broker REGISTRATIONS_RABBITMQ_PASSWORD=test-registrations-broker "
                + "NOTIFICATIONS_RABBITMQ_PASSWORD=test-notifications-broker PAYMENTS_RABBITMQ_PASSWORD=test-payments-broker sh /provision.sh")
                .formatted(RABBIT.getAdminUsername(), RABBIT.getAdminPassword()));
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
        registry.add("spring.rabbitmq.username", () -> "core");
        registry.add("spring.rabbitmq.password", () -> BROKER_PASSWORD);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> realmUrl(REALM) + "/protocol/openid-connect/certs");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> realmUrl(REALM));
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcClient jdbc;

    /** Template e admin do teste, com a credencial de administração. */
    protected final RabbitTemplate rabbit = ADMIN_RABBIT;
    protected final AmqpAdmin admin = ADMIN_AMQP;

    public record Response(int status, String body, HttpResponseHeaders headers) {
        public JsonNode json() {
            return JSON.readTree(body);
        }

        public String header(String name) {
            return headers.first(name);
        }
    }

    public record HttpResponseHeaders(java.net.http.HttpHeaders raw) {
        String first(String name) {
            return raw.firstValue(name).orElse(null);
        }
    }

    @BeforeEach
    void resetDatabase() {
        // preserva o seed (organizações, vínculos e as linhas de outbox da V2), já marcadas como publicadas
        jdbc.sql("UPDATE outbox SET published_at = now() WHERE type = 'organization.member-added.v1' AND published_at IS NULL").update();
        jdbc.sql("DELETE FROM idempotency_key").update();
        jdbc.sql("DELETE FROM activity").update();
        jdbc.sql("DELETE FROM event").update();
        jdbc.sql("DELETE FROM outbox WHERE type <> 'organization.member-added.v1'").update();
    }

    /** Envelopes (ADR-008) das linhas da outbox de um tipo, na ordem de inserção. */
    protected java.util.List<JsonNode> outboxEnvelopes(String type) {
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

    /** Volta as linhas de seed a pendentes, para provar a publicação delas. */
    protected void markSeedPending() {
        jdbc.sql("UPDATE outbox SET published_at = NULL WHERE type = 'organization.member-added.v1'").update();
    }

    /** Enfileira N linhas pendentes de teste, sem tocar o broker. */
    protected void insertPendingOutbox(int count, String type) {
        for (int i = 0; i < count; i++) {
            jdbc.sql("INSERT INTO outbox (message_id, type, aggregate_id, aggregate_version, payload, correlation_id, occurred_at)"
                    + " VALUES (?, ?, ?, 1, '{\"eventId\":\"x\"}'::jsonb, ?, now())")
                    .params(java.util.UUID.randomUUID(), type, java.util.UUID.randomUUID().toString(), java.util.UUID.randomUUID()).update();
        }
    }

    protected static String realmUrl(String realm) {
        return KEYCLOAK.getAuthServerUrl().replaceAll("/$", "") + "/realms/" + realm;
    }

    /** Token real do usuário de seed (ex.: "organizer"), com o realm versionado. */
    protected static String token(String user) {
        return TOKENS.compute(user, (u, cached) -> cached != null && Instant.now().isBefore(cached.expiresAt().minusSeconds(30))
                ? cached : cache(fetchToken(REALM, TEST_CLIENT, u + "@eventhub.local", SEED_PASSWORD))).value();
    }

    /** O realm emite tokens de 5 min, menos que a suíte inteira: o cache renova pelo `exp` do próprio token. */
    private static CachedToken cache(String token) {
        var claims = JSON.readTree(java.util.Base64.getUrlDecoder().decode(token.split("\\.")[1]));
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

    /** Usuário autenticado no realm, mas sem nenhum dos papéis PARTICIPANT, ORGANIZER ou ADMIN. */
    protected static String tokenWithoutRoles() throws IOException, InterruptedException {
        try {
            adminPost("/admin/realms/" + REALM + "/users", """
                    {"username":"norole@eventhub.local","email":"norole@eventhub.local","emailVerified":true,
                     "enabled":true,"firstName":"No","lastName":"Role",
                     "attributes":{"cpfCnpj":["52998224725"],"postalCode":["01310100"],"address":["Rua A"],
                       "addressNumber":["1"],"province":["Centro"],"cityName":["Sao Paulo"],"state":["SP"]},
                     "credentials":[{"type":"password","value":"%s","temporary":false}]}
                    """.formatted(SEED_PASSWORD));
        } catch (IllegalStateException alreadyExists) {
            // criado por um teste anterior
        }
        return fetchToken(REALM, TEST_CLIENT, "norole@eventhub.local", SEED_PASSWORD);
    }

    /** Token real com validade de 1 s, já expirado quando o método retorna. */
    protected static String expiredToken() throws IOException, InterruptedException {
        try {
            adminPost("/admin/realms/" + REALM + "/clients", """
                    {"clientId":"it-short","publicClient":true,"directAccessGrantsEnabled":true,
                     "attributes":{"access.token.lifespan":"1"}}
                    """);
        } catch (IllegalStateException alreadyExists) {
            // criado por um teste anterior
        }
        var token = fetchToken(REALM, "it-short", "participant@eventhub.local", SEED_PASSWORD);
        Thread.sleep(8_000);
        return token;
    }

    private static void createDirectAccessClient() throws IOException, InterruptedException {
        adminPost("/admin/realms/" + REALM + "/clients", """
                {"clientId":"%s","publicClient":true,"directAccessGrantsEnabled":true,"standardFlowEnabled":false}
                """.formatted(TEST_CLIENT));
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

    protected Response call(String method, String path, String token, String body, String... headers) {
        try {
            var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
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
            return new Response(res.statusCode(), res.body(), new HttpResponseHeaders(res.headers()));
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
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
