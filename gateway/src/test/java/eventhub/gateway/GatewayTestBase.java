package eventhub.gateway;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import dasniko.testcontainers.keycloak.KeycloakContainer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** Keycloak real em contêiner e um upstream simulado que guarda o último pedido recebido. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class GatewayTestBase {

    static final String PASSWORD = "test-seed-password";
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final HttpClient HTTP = HttpClient.newHttpClient();

    static final KeycloakContainer KEYCLOAK = new KeycloakContainer("quay.io/keycloak/keycloak:26.5.2")
            .withRealmImportFile("eventhub-realm.json")
            .withEnv("PUBLIC_PORT", "8080")
            .withEnv("NOTIFICATIONS_CLIENT_SECRET", "test-notifications-secret")
            .withEnv("PAYMENTS_CLIENT_SECRET", "test-payments-secret")
            .withEnv("SEED_USER_PASSWORD", PASSWORD);

    static final AtomicReference<Headers> UPSTREAM_HEADERS = new AtomicReference<>();
    static final AtomicReference<String> UPSTREAM_PATH = new AtomicReference<>();
    static final AtomicReference<Headers> REGISTRATIONS_HEADERS = new AtomicReference<>();
    static final AtomicReference<String> REGISTRATIONS_PATH = new AtomicReference<>();
    static HttpServer upstream;
    static HttpServer registrationsUpstream;
    static final AtomicReference<Headers> PAYMENTS_HEADERS = new AtomicReference<>();
    static final AtomicReference<String> PAYMENTS_PATH = new AtomicReference<>();
    static HttpServer paymentsUpstream;
    static final AtomicReference<Headers> REPORTS_HEADERS = new AtomicReference<>();
    static final AtomicReference<String> REPORTS_PATH = new AtomicReference<>();
    static HttpServer reportsUpstream;

    static {
        KEYCLOAK.start();
        try {
            upstream = startUpstream(UPSTREAM_HEADERS, UPSTREAM_PATH);
            registrationsUpstream = startUpstream(REGISTRATIONS_HEADERS, REGISTRATIONS_PATH);
            paymentsUpstream = startUpstream(PAYMENTS_HEADERS, PAYMENTS_PATH);
            reportsUpstream = startUpstream(REPORTS_HEADERS, REPORTS_PATH);
            adminPost("/admin/realms/eventhub/clients",
                    "{\"clientId\":\"it-client\",\"publicClient\":true,\"directAccessGrantsEnabled\":true}");
            adminPost("/admin/realms", """
                    {"realm":"other","enabled":true,
                     "clients":[{"clientId":"it-client","publicClient":true,"directAccessGrantsEnabled":true}],
                     "users":[{"username":"intruder","enabled":true,"email":"i@x.test","emailVerified":true,
                       "firstName":"I","lastName":"I","credentials":[{"type":"password","value":"pw","temporary":false}]}]}
                    """);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("CORE_URL", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        registry.add("REGISTRATIONS_URL", () -> "http://127.0.0.1:" + registrationsUpstream.getAddress().getPort());
        registry.add("PAYMENTS_URL", () -> "http://127.0.0.1:" + paymentsUpstream.getAddress().getPort());
        registry.add("REPORTS_URL", () -> "http://127.0.0.1:" + reportsUpstream.getAddress().getPort());
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> realm("eventhub") + "/protocol/openid-connect/certs");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> realm("eventhub"));
    }

    /** Upstream simulado que guarda o caminho e os cabeçalhos do último pedido recebido. */
    private static HttpServer startUpstream(AtomicReference<Headers> headers, AtomicReference<String> path)
            throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            headers.set(exchange.getRequestHeaders());
            path.set(exchange.getRequestURI().getPath());
            var body = "[]".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    @LocalServerPort
    int port;

    static String realm(String name) {
        return KEYCLOAK.getAuthServerUrl().replaceAll("/$", "") + "/realms/" + name;
    }

    static String token(String realm, String user, String password) throws IOException, InterruptedException {
        return post(realm(realm) + "/protocol/openid-connect/token", null, form(Map.of("grant_type", "password",
                "client_id", "it-client", "username", user, "password", password)), "application/x-www-form-urlencoded");
    }

    static void adminPost(String path, String json) throws IOException, InterruptedException {
        var admin = post(KEYCLOAK.getAuthServerUrl().replaceAll("/$", "") + "/realms/master/protocol/openid-connect/token", null,
                form(Map.of("grant_type", "password", "client_id", "admin-cli", "username", KEYCLOAK.getAdminUsername(),
                        "password", KEYCLOAK.getAdminPassword())), "application/x-www-form-urlencoded");
        var req = HttpRequest.newBuilder(URI.create(KEYCLOAK.getAuthServerUrl().replaceAll("/$", "") + path))
                .header("Authorization", "Bearer " + admin).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        var res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) {
            throw new IllegalStateException(path + " " + res.statusCode() + " " + res.body());
        }
    }

    private static String post(String url, String bearer, String body, String contentType) throws IOException, InterruptedException {
        var res = HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IllegalStateException(url + " " + res.statusCode() + " " + res.body());
        }
        return JSON.readTree(res.body()).get("access_token").asString();
    }

    static String form(Map<String, String> fields) {
        var sb = new StringBuilder();
        fields.forEach((k, v) -> sb.append(sb.isEmpty() ? "" : "&").append(URLEncoder.encode(k, StandardCharsets.UTF_8))
                .append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
        return sb.toString();
    }

    HttpResponse<String> post(String path, String token, String body, String... headers)
            throws IOException, InterruptedException {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        return HTTP.send(b.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> get(String path, String token, String... headers) throws IOException, InterruptedException {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        return HTTP.send(b.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
