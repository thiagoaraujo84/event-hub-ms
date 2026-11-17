package eventhub.asaasstub;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** HTTP real contra o stub numa porta livre, e um receptor de webhook também real. */
class AsaasStubTest {

    private static final String KEY = "test-api-key";
    private static final String TOKEN = "test-webhook-token-with-32-chars!";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private AsaasStub stub;
    private HttpServer receiver;
    private final LinkedBlockingQueue<Delivery> deliveries = new LinkedBlockingQueue<>();

    private record Delivery(String token, JsonNode body) {
    }

    @BeforeEach
    void start() throws Exception {
        receiver = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        receiver.createContext("/hook", exchange -> {
            var body = JSON.readTree(exchange.getRequestBody().readAllBytes());
            deliveries.add(new Delivery(exchange.getRequestHeaders().getFirst("asaas-access-token"), body));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        receiver.start();
        stub = AsaasStub.start(0, KEY, "http://localhost:" + receiver.getAddress().getPort() + "/hook", TOKEN);
    }

    @AfterEach
    void stop() {
        stub.stop();
        receiver.stop(0);
    }

    @Test
    void asaasRoutesLiveUnderV3AndRequireTheApiKey() throws Exception {
        assertThat(stub.baseUrl()).endsWith("/v3");
        var wrong = HTTP.send(HttpRequest.newBuilder(URI.create(stub.baseUrl() + "/customers?externalReference=x"))
                .header("access_token", "wrong").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(wrong.statusCode()).isEqualTo(401);
        var missing = HTTP.send(HttpRequest.newBuilder(URI.create(stub.baseUrl() + "/customers?externalReference=x"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(missing.statusCode()).isEqualTo(401);
    }

    @Test
    void customersAreCreatedAndFoundByExternalReference() throws Exception {
        var created = post("/customers", """
                {"name":"S Smoke","cpfCnpj":"52998224725","externalReference":"p-1","notificationDisabled":true}
                """);
        assertThat(created.statusCode()).isEqualTo(200);
        var id = json(created).path("id").asString();
        assertThat(id).startsWith("cus_");

        var found = json(get("/customers?externalReference=p-1"));
        assertThat(found.path("data")).hasSize(1);
        assertThat(found.path("data").get(0).path("id").asString()).isEqualTo(id);
        assertThat(json(get("/customers?externalReference=other")).path("data")).isEmpty();

        var state = stub.state();
        assertThat(state.path("customers").get(0).path("externalReference").asString()).isEqualTo("p-1");
        assertThat(state.path("customers").get(0).path("notificationDisabled").asBoolean()).isTrue();
    }

    @Test
    void paymentsAreCreatedListedFetchedAndDeleted() throws Exception {
        var payment = json(post("/payments", paymentBody("r-1")));
        var id = payment.path("id").asString();
        assertThat(id).startsWith("pay_");
        assertThat(payment.path("invoiceUrl").asString()).isNotBlank();
        assertThat(payment.path("status").asString()).isEqualTo("PENDING");

        assertThat(json(get("/payments?externalReference=r-1")).path("data")).hasSize(1);
        assertThat(json(get("/payments/" + id)).path("value").decimalValue()).isEqualByComparingTo("50.00");

        assertThat(delete("/payments/" + id).statusCode()).isEqualTo(200);
        assertThat(delete("/payments/" + id).statusCode()).isEqualTo(404);
        assertThat(json(get("/payments?externalReference=r-1")).path("data")).isEmpty();
        assertThat(get("/payments/" + id).statusCode()).isEqualTo(404);
        assertThat(stub.state().path("payments").get(0).path("deleted").asBoolean()).isTrue();
    }

    @Test
    void payMarksTheChargeConfirmedAndDeliversTheWebhookWithTheToken() throws Exception {
        var id = json(post("/payments", paymentBody("r-2"))).path("id").asString();

        var pay = HTTP.send(HttpRequest.newBuilder(URI.create(stub.rootUrl() + "/__stub/payments/" + id + "/pay"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(pay.statusCode()).isEqualTo(200);

        var delivery = deliveries.poll(5, TimeUnit.SECONDS);
        assertThat(delivery).isNotNull();
        assertThat(delivery.token()).isEqualTo(TOKEN);
        assertThat(delivery.body().path("event").asString()).isEqualTo("PAYMENT_CONFIRMED");
        assertThat(delivery.body().path("id").asString()).startsWith("evt_");
        assertThat(delivery.body().path("payment").path("id").asString()).isEqualTo(id);
        assertThat(delivery.body().path("payment").path("externalReference").asString()).isEqualTo("r-2");
        assertThat(json(get("/payments/" + id)).path("status").asString()).isEqualTo("CONFIRMED");

        stub.pay(id);
        var second = deliveries.poll(5, TimeUnit.SECONDS);
        assertThat(second.body().path("id").asString()).isNotEqualTo(delivery.body().path("id").asString());
    }

    @Test
    void anyEventTypeIsDeliveredWithANewIdTheChargeAndTheToken() throws Exception {
        var id = json(post("/payments", paymentBody("r-7"))).path("id").asString();

        assertThat(stub.deliverEvent(id, "PAYMENT_OVERDUE")).isEqualTo(200);
        var first = deliveries.poll(5, TimeUnit.SECONDS);
        assertThat(first.token()).isEqualTo(TOKEN);
        assertThat(first.body().path("event").asString()).isEqualTo("PAYMENT_OVERDUE");
        assertThat(first.body().path("id").asString()).startsWith("evt_");
        assertThat(first.body().path("payment").path("id").asString()).isEqualTo(id);

        var control = HTTP.send(HttpRequest.newBuilder(URI.create(
                stub.rootUrl() + "/__stub/payments/" + id + "/events/PAYMENT_CREDIT_CARD_CAPTURE_REFUSED"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(control.statusCode()).isEqualTo(200);
        assertThat(json(control).path("webhookStatus").asInt()).isEqualTo(200);
        var second = deliveries.poll(5, TimeUnit.SECONDS);
        assertThat(second.body().path("event").asString()).isEqualTo("PAYMENT_CREDIT_CARD_CAPTURE_REFUSED");
        assertThat(second.body().path("id").asString()).isNotEqualTo(first.body().path("id").asString());
        assertThat(json(get("/payments/" + id)).path("status").asString()).as("o estado da cobrança não muda")
                .isEqualTo("PENDING");

        assertThat(stub.deliverEvent("pay_unknown", "PAYMENT_OVERDUE")).isEqualTo(404);
    }

    @Test
    void stateListsTheRequestsReceived() throws Exception {
        get("/customers?externalReference=p-9");
        post("/payments", paymentBody("r-9"));
        var state = JSON.readTree(HTTP.send(HttpRequest.newBuilder(URI.create(stub.rootUrl() + "/__stub/state")).GET()
                .build(), HttpResponse.BodyHandlers.ofString()).body());
        assertThat(state.path("requests").toString()).contains("GET /v3/customers", "POST /v3/payments");
        assertThat(stub.requests("POST /v3/payments")).isEqualTo(1);
    }

    @Test
    void failureControlsAffectOnlyTheNextMatchingCall() throws Exception {
        stub.failNext("POST /v3/payments", 500);
        assertThat(post("/payments", paymentBody("r-3")).statusCode()).isEqualTo(500);
        assertThat(json(get("/payments?externalReference=r-3")).path("data")).isEmpty();
        assertThat(post("/payments", paymentBody("r-3")).statusCode()).isEqualTo(200);

        stub.failNextAfterEffect("POST /v3/payments", 500);
        assertThat(post("/payments", paymentBody("r-4")).statusCode()).isEqualTo(500);
        assertThat(json(get("/payments?externalReference=r-4")).path("data")).hasSize(1);

        stub.delayNext("GET /v3/customers", Duration.ofMillis(1500));
        var slowClient = HttpClient.newBuilder().build();
        var started = System.nanoTime();
        slowClient.send(HttpRequest.newBuilder(URI.create(stub.baseUrl() + "/customers?externalReference=x"))
                .header("access_token", KEY).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(1400));
    }

    @Test
    void idsAreNotReusedAfterARestart() throws Exception {
        var first = json(post("/payments", paymentBody("r-6"))).path("id").asString();
        stub.stop();
        stub = AsaasStub.start(0, KEY, "http://localhost:" + receiver.getAddress().getPort() + "/hook", TOKEN);

        var second = json(post("/payments", paymentBody("r-6"))).path("id").asString();

        assertThat(second).startsWith("pay_").isNotEqualTo(first);
    }

    @Test
    void chargeCanBeChangedForProviderCheckScenarios() throws Exception {
        var id = json(post("/payments", paymentBody("r-5"))).path("id").asString();
        stub.setCharge(id, "RECEIVED", new java.math.BigDecimal("49.00"));
        var charge = json(get("/payments/" + id));
        assertThat(charge.path("status").asString()).isEqualTo("RECEIVED");
        assertThat(charge.path("value").decimalValue()).isEqualByComparingTo("49.00");
    }

    // ---- página de fatura (S14 research R6, FR-021a) ----

    @Test
    void invoicePageShowsAmountDueDateAndPayButtonWithoutApiKey() throws Exception {
        var id = json(post("/payments", paymentBody("r-10"))).path("id").asString();

        var page = page("/i/" + id);

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.headers().firstValue("Content-Type")).hasValue("text/html; charset=utf-8");
        assertThat(page.body()).contains("Fatura " + id, "R$ 50,00", "2026-11-20", "Pagar")
                .contains("method=\"post\"", "action=\"/i/" + id + "/pay\"")
                .doesNotContain("<script");
        assertThat(stub.requests("GET /i/")).isZero();
    }

    @Test
    void invoicePageOfUnknownOrDeletedChargeIsNotFound() throws Exception {
        var unknown = page("/i/pay_desconhecida");
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(unknown.body()).contains("Fatura inexistente");

        var id = json(post("/payments", paymentBody("r-11"))).path("id").asString();
        delete("/payments/" + id);
        var removed = page("/i/" + id);
        assertThat(removed.statusCode()).isEqualTo(404);
        assertThat(removed.body()).contains("Fatura inexistente").doesNotContain("Pagar");
    }

    @Test
    void invoiceUrlUsesThePublicUrlWhenConfigured() throws Exception {
        var id = json(post("/payments", paymentBody("r-12"))).path("id").asString();
        assertThat(json(get("/payments/" + id)).path("invoiceUrl").asString())
                .isEqualTo(stub.rootUrl() + "/i/" + id);

        stub.stop();
        stub = AsaasStub.start(0, KEY, "http://localhost:" + receiver.getAddress().getPort() + "/hook", TOKEN,
                "http://exemplo.test:9999");
        var created = json(post("/payments", paymentBody("r-13")));
        assertThat(created.path("invoiceUrl").asString())
                .isEqualTo("http://exemplo.test:9999/i/" + created.path("id").asString());
    }

    @Test
    void invoicePageEscapesHtml() throws Exception {
        var body = """
                {"customer":"cus_1","billingType":"UNDEFINED","value":50.00,"dueDate":"<b>&\\"x</b>",
                 "externalReference":"<script>alert(1)</script>","description":"Inscrição"}
                """;
        var id = json(post("/payments", body)).path("id").asString();

        var page = page("/i/" + id).body();

        assertThat(page).contains("&lt;b&gt;&amp;&quot;x&lt;/b&gt;")
                .doesNotContain("<b>", "<script", "alert(1)");
    }

    @Test
    void payingThroughTheInvoicePageDeliversTheWebhookOnceAndShowsItPaid() throws Exception {
        var id = json(post("/payments", paymentBody("r-14"))).path("id").asString();

        var pay = HTTP.send(HttpRequest.newBuilder(URI.create(stub.rootUrl() + "/i/" + id + "/pay"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());

        assertThat(pay.statusCode()).isEqualTo(303);
        assertThat(pay.headers().firstValue("Location")).hasValue("/i/" + id);
        var delivery = deliveries.poll(5, TimeUnit.SECONDS);
        assertThat(delivery).isNotNull();
        assertThat(delivery.token()).isEqualTo(TOKEN);
        assertThat(delivery.body().path("event").asString()).isEqualTo("PAYMENT_CONFIRMED");
        assertThat(delivery.body().path("payment").path("id").asString()).isEqualTo(id);
        assertThat(page("/i/" + id).body()).contains("Fatura paga").doesNotContain(">Pagar<");

        var again = HTTP.send(HttpRequest.newBuilder(URI.create(stub.rootUrl() + "/i/" + id + "/pay"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(again.statusCode()).isEqualTo(303);
        assertThat(deliveries.poll(500, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void payingARemovedChargeThroughTheInvoicePageIsNotFoundWithoutWebhook() throws Exception {
        var id = json(post("/payments", paymentBody("r-15"))).path("id").asString();
        delete("/payments/" + id);

        var pay = HTTP.send(HttpRequest.newBuilder(URI.create(stub.rootUrl() + "/i/" + id + "/pay"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());

        assertThat(pay.statusCode()).isEqualTo(404);
        assertThat(pay.body()).contains("Fatura inexistente");
        assertThat(deliveries.poll(500, TimeUnit.MILLISECONDS)).isNull();
    }

    private static String paymentBody(String externalReference) {
        return """
                {"customer":"cus_1","billingType":"UNDEFINED","value":50.00,"dueDate":"2026-11-20",
                 "externalReference":"%s","description":"Inscrição"}
                """.formatted(externalReference);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return HTTP.send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> delete(String path) throws Exception {
        return HTTP.send(request(path).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> page(String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(stub.rootUrl() + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(stub.baseUrl() + path)).header("access_token", KEY);
    }

    private static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }
}
