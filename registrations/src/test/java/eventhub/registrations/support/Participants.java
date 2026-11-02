package eventhub.registrations.support;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.json.JsonMapper;

/**
 * Participantes extras no Keycloak, com o papel PARTICIPANT, para os testes que precisam de vários usuários
 * distintos (concorrência). Criados uma vez por JVM, pela Admin API; os tokens ficam em cache.
 */
public final class Participants {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final List<String> TOKENS = new ArrayList<>();
    private static final List<UUID> IDS = new ArrayList<>();

    private Participants() {
    }

    /** Garante ao menos {@code count} participantes e devolve o token do i-ésimo (a partir de 0). */
    public static synchronized String token(int index) {
        ensure(index + 1);
        return TOKENS.get(index);
    }

    /** O `sub` do i-ésimo participante. */
    public static synchronized UUID id(int index) {
        ensure(index + 1);
        return IDS.get(index);
    }

    private static void ensure(int count) {
        try {
            while (IDS.size() < count) {
                var i = IDS.size();
                var username = "p" + i + "@eventhub.local";
                var admin = IntegrationTestBase.adminToken();
                var base = IntegrationTestBase.KEYCLOAK.getAuthServerUrl().replaceAll("/$", "");
                var exists = lookup(base, admin, username);
                if (exists == null) {
                    createUser(base, admin, username);
                    exists = lookup(base, admin, username);
                }
                mapRole(base, admin, exists);
                IDS.add(UUID.fromString(exists));
                TOKENS.add(IntegrationTestBase.fetchToken(IntegrationTestBase.REALM, IntegrationTestBase.TEST_CLIENT,
                        username, IntegrationTestBase.SEED_PASSWORD));
            }
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String lookup(String base, String admin, String username) throws IOException, InterruptedException {
        var res = send(base + "/admin/realms/eventhub/users?exact=true&username=" + username, admin, "GET", null);
        var users = JSON.readTree(res.body());
        return users.isEmpty() ? null : users.get(0).get("id").asString();
    }

    private static void createUser(String base, String admin, String username) throws IOException, InterruptedException {
        var body = """
                {"username":"%1$s","email":"%1$s","emailVerified":true,"enabled":true,"firstName":"P","lastName":"Part",
                 "attributes":{"cpfCnpj":["52998224725"],"postalCode":["01310100"],"address":["Rua A"],
                   "addressNumber":["1"],"province":["Centro"],"cityName":["Sao Paulo"],"state":["SP"]},
                 "credentials":[{"type":"password","value":"%2$s","temporary":false}]}
                """.formatted(username, IntegrationTestBase.SEED_PASSWORD);
        var res = send(base + "/admin/realms/eventhub/users", admin, "POST", body);
        if (res.statusCode() >= 300) {
            throw new IllegalStateException("criar " + username + ": " + res.statusCode() + " " + res.body());
        }
    }

    private static void mapRole(String base, String admin, String userId) throws IOException, InterruptedException {
        var role = send(base + "/admin/realms/eventhub/roles/PARTICIPANT", admin, "GET", null).body();
        var res = send(base + "/admin/realms/eventhub/users/" + userId + "/role-mappings/realm", admin, "POST",
                "[" + role + "]");
        if (res.statusCode() >= 300) {
            throw new IllegalStateException("mapear papel: " + res.statusCode() + " " + res.body());
        }
    }

    private static HttpResponse<String> send(String url, String admin, String method, String body)
            throws IOException, InterruptedException {
        var b = HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + admin);
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
