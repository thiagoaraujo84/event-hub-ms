package eventhub.asaasstub;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Stub do Asaas (research R12): as rotas que Pagamentos usa, sob `/v3` como na URL real, com estado em memória, e os
 * controles para os testes e o smoke na raiz (`/__stub/...`). Não é contrato público: segue a documentação do Asaas
 * (`{ data: [...] }` nas listas, chave no cabeçalho `access_token`, webhook com `asaas-access-token`). Não registra
 * corpo de pedido em log nenhum.
 *
 * <p>A página de fatura (`GET /i/{id}`, S14 research R6) é o equivalente local do link público de fatura do Asaas:
 * mostra valor, vencimento e o botão "Pagar". É infraestrutura de teste, não contrato.
 */
public final class AsaasStub {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record Charge(String id, String customer, String externalReference, String billingType, String dueDate,
                          String invoiceUrl) {
    }

    private record Fault(String route, int status, boolean afterEffect, Duration delay) {
    }

    private final HttpServer server;
    private final String apiKey;
    private volatile String webhookUrl;
    private final String webhookToken;
    /** Base do `invoiceUrl` vista pelo navegador (`STUB_PUBLIC_URL`); nula usa {@link #rootUrl()}. */
    private final String publicUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private final Map<String, ObjectNode> customers = new LinkedHashMap<>();
    private final Map<String, Charge> charges = new LinkedHashMap<>();
    private final Map<String, String> chargeStatus = new HashMap<>();
    private final Map<String, BigDecimal> chargeValue = new HashMap<>();
    private final Map<String, Boolean> deleted = new HashMap<>();
    private final List<String> requests = new ArrayList<>();
    private final List<Fault> faults = new ArrayList<>();

    private AsaasStub(HttpServer server, String apiKey, String webhookUrl, String webhookToken, String publicUrl) {
        this.server = server;
        this.apiKey = apiKey;
        this.webhookUrl = webhookUrl;
        this.webhookToken = webhookToken;
        this.publicUrl = publicUrl == null || publicUrl.isBlank() ? null : publicUrl.replaceAll("/+$", "");
    }

    /** Porta 0 escolhe uma livre. */
    public static AsaasStub start(int port, String apiKey, String webhookUrl, String webhookToken) throws IOException {
        return start(port, apiKey, webhookUrl, webhookToken, null);
    }

    /** Com `publicUrl`, o `invoiceUrl` usa esse endereço (o que o navegador alcança) em vez de {@link #rootUrl()}. */
    public static AsaasStub start(int port, String apiKey, String webhookUrl, String webhookToken, String publicUrl)
            throws IOException {
        var server = HttpServer.create(new InetSocketAddress(port), 0);
        var stub = new AsaasStub(server, apiKey, webhookUrl, webhookToken, publicUrl);
        server.createContext("/", stub::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return stub;
    }

    public void stop() {
        server.stop(0);
    }

    public String rootUrl() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    public String baseUrl() {
        return rootUrl() + "/v3";
    }

    // ---- controles para os testes (os mesmos efeitos das rotas /__stub) ----

    /** Nos testes, o endereço do webhook só é conhecido depois que a aplicação sobe numa porta livre. */
    public void setWebhookUrl(String webhookUrl) {
        this.webhookUrl = webhookUrl;
    }

    /** Esquece clientes, cobranças, pedidos e falhas pendentes. */
    public synchronized void reset() {
        customers.clear();
        charges.clear();
        chargeStatus.clear();
        chargeValue.clear();
        deleted.clear();
        requests.clear();
        faults.clear();
    }

    /** A próxima chamada à rota (ex.: "POST /v3/payments") responde `status` sem efeito. */
    public synchronized void failNext(String route, int status) {
        faults.add(new Fault(route, status, false, Duration.ZERO));
    }

    /** A próxima chamada à rota tem efeito (a cobrança é criada), mas responde `status`: criação interrompida. */
    public synchronized void failNextAfterEffect(String route, int status) {
        faults.add(new Fault(route, status, true, Duration.ZERO));
    }

    /** A próxima chamada à rota demora `delay` antes de responder normalmente. */
    public synchronized void delayNext(String route, Duration delay) {
        faults.add(new Fault(route, 0, false, delay));
    }

    /** Muda o estado e o valor que o `GET /v3/payments/{id}` devolve (conferência do webhook). */
    public synchronized void setCharge(String id, String status, BigDecimal value) {
        chargeStatus.put(id, status);
        chargeValue.put(id, value);
    }

    /** Marca a cobrança paga e entrega `PAYMENT_CONFIRMED` ao webhook configurado; devolve o status HTTP da entrega. */
    public int pay(String id) throws IOException, InterruptedException {
        ObjectNode event;
        synchronized (this) {
            var charge = charges.get(id);
            if (charge == null || deleted.getOrDefault(id, false)) {
                return 404;
            }
            chargeStatus.put(id, "CONFIRMED");
            event = JSON.createObjectNode();
            event.put("id", "evt_" + UUID.randomUUID().toString().replace("-", ""));
            event.put("event", "PAYMENT_CONFIRMED");
            event.set("payment", chargeJson(charge));
        }
        return deliver(event);
    }

    /**
     * Entrega ao webhook um evento do tipo pedido para a cobrança (ex.: PAYMENT_OVERDUE), sem mudar o estado dela; o
     * teste ajusta o estado com {@link #setCharge}. Devolve o status HTTP da entrega, ou 404 se a cobrança não existe.
     */
    public int deliverEvent(String id, String eventType) throws IOException, InterruptedException {
        ObjectNode event;
        synchronized (this) {
            var charge = charges.get(id);
            if (charge == null) {
                return 404;
            }
            event = JSON.createObjectNode();
            event.put("id", "evt_" + UUID.randomUUID().toString().replace("-", ""));
            event.put("event", eventType);
            event.set("payment", chargeJson(charge));
        }
        return deliver(event);
    }

    /** Entrega um evento qualquer ao webhook, com o token configurado. */
    public int deliver(JsonNode event) throws IOException, InterruptedException {
        var response = http.send(HttpRequest.newBuilder(URI.create(webhookUrl))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("asaas-access-token", webhookToken)
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(event))).build(),
                HttpResponse.BodyHandlers.discarding());
        return response.statusCode();
    }

    public synchronized JsonNode state() {
        var state = JSON.createObjectNode();
        var customerList = state.putArray("customers");
        for (var c : customers.values()) {
            var item = customerList.addObject();
            item.put("id", c.path("id").asString());
            item.put("externalReference", c.path("externalReference").asString(null));
            item.put("notificationDisabled", c.path("notificationDisabled").asBoolean(false));
        }
        var paymentList = state.putArray("payments");
        for (var charge : charges.values()) {
            var item = chargeJson(charge);
            item.put("deleted", deleted.getOrDefault(charge.id(), false));
            paymentList.add(item);
        }
        var requestList = state.putArray("requests");
        requests.forEach(requestList::add);
        return state;
    }

    /** Quantas chamadas a rota recebeu (ex.: "POST /v3/payments"). */
    public synchronized long requests(String route) {
        return requests.stream().filter(r -> r.startsWith(route)).count();
    }

    public synchronized String chargeIdFor(String externalReference) {
        return charges.values().stream().filter(c -> c.externalReference().equals(externalReference))
                .map(Charge::id).findFirst().orElse(null);
    }

    // ---- HTTP ----

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var method = exchange.getRequestMethod();
            var path = exchange.getRequestURI().getPath();
            if (path.startsWith("/__stub/")) {
                control(exchange, method, path);
                return;
            }
            if (path.startsWith("/i/")) {
                invoice(exchange, method, path);
                return;
            }
            if (!path.startsWith("/v3/")) {
                send(exchange, 404, error("not_found"));
                return;
            }
            var route = method + " " + path;
            Fault fault;
            synchronized (this) {
                requests.add(route);
                fault = takeFault(route);
            }
            if (!apiKey.equals(exchange.getRequestHeaders().getFirst("access_token"))) {
                send(exchange, 401, error("invalid_access_token"));
                return;
            }
            if (fault != null && fault.delay().isPositive()) {
                Thread.sleep(fault.delay());
            }
            if (fault != null && fault.status() > 0 && !fault.afterEffect()) {
                send(exchange, fault.status(), error("stub_failure"));
                return;
            }
            var result = asaas(method, path, query(exchange), exchange.getRequestBody().readAllBytes());
            if (fault != null && fault.status() > 0) {
                send(exchange, fault.status(), error("stub_failure"));
                return;
            }
            send(exchange, result.status(), result.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            send(exchange, 400, error("invalid_request"));
        }
    }

    private record Result(int status, JsonNode body) {
    }

    private synchronized Result asaas(String method, String path, Map<String, String> query, byte[] body) {
        if (path.equals("/v3/customers") && method.equals("GET")) {
            var ref = query.get("externalReference");
            var data = JSON.createArrayNode();
            customers.values().stream().filter(c -> c.path("externalReference").asString("").equals(ref))
                    .forEach(data::add);
            return list(data);
        }
        if (path.equals("/v3/customers") && method.equals("POST")) {
            var customer = (ObjectNode) JSON.readTree(body);
            var id = newId("cus_");
            customer.put("id", id);
            customers.put(id, customer);
            return new Result(200, customer);
        }
        if (path.equals("/v3/payments") && method.equals("GET")) {
            var ref = query.get("externalReference");
            var data = JSON.createArrayNode();
            charges.values().stream()
                    .filter(c -> c.externalReference().equals(ref) && !deleted.getOrDefault(c.id(), false))
                    .forEach(c -> data.add(chargeJson(c)));
            return list(data);
        }
        if (path.equals("/v3/payments") && method.equals("POST")) {
            var request = JSON.readTree(body);
            var id = newId("pay_");
            var charge = new Charge(id, request.path("customer").asString(), request.path("externalReference").asString(),
                    request.path("billingType").asString(), request.path("dueDate").asString(),
                    (publicUrl != null ? publicUrl : rootUrl()) + "/i/" + id);
            charges.put(id, charge);
            chargeStatus.put(id, "PENDING");
            chargeValue.put(id, request.path("value").decimalValue());
            return new Result(200, chargeJson(charge));
        }
        if (path.startsWith("/v3/payments/")) {
            var id = path.substring("/v3/payments/".length());
            var charge = charges.get(id);
            if (charge == null || deleted.getOrDefault(id, false)) {
                return new Result(404, error("not_found"));
            }
            if (method.equals("GET")) {
                return new Result(200, chargeJson(charge));
            }
            if (method.equals("DELETE")) {
                deleted.put(id, true);
                var response = JSON.createObjectNode();
                response.put("deleted", true);
                response.put("id", id);
                return new Result(200, response);
            }
        }
        return new Result(404, error("not_found"));
    }

    private void control(HttpExchange exchange, String method, String path) throws IOException, InterruptedException {
        if (method.equals("GET") && path.equals("/__stub/state")) {
            send(exchange, 200, state());
            return;
        }
        if (method.equals("POST") && path.startsWith("/__stub/payments/") && path.endsWith("/pay")) {
            var id = path.substring("/__stub/payments/".length(), path.length() - "/pay".length());
            var delivered = pay(id);
            var response = JSON.createObjectNode();
            response.put("webhookStatus", delivered);
            send(exchange, delivered == 404 ? 404 : 200, response);
            return;
        }
        if (method.equals("POST") && path.startsWith("/__stub/payments/") && path.contains("/events/")) {
            var rest = path.substring("/__stub/payments/".length());
            var id = rest.substring(0, rest.indexOf("/events/"));
            var delivered = deliverEvent(id, rest.substring(rest.indexOf("/events/") + "/events/".length()));
            var response = JSON.createObjectNode();
            response.put("webhookStatus", delivered);
            send(exchange, delivered == 404 ? 404 : 200, response);
            return;
        }
        send(exchange, 404, error("not_found"));
    }

    // ---- página de fatura (S14 research R6, FR-021a) ----

    private void invoice(HttpExchange exchange, String method, String path) throws IOException {
        var id = path.substring("/i/".length());
        if (method.equals("GET") && !id.contains("/")) {
            Charge charge;
            String status;
            BigDecimal value;
            synchronized (this) {
                charge = charges.get(id);
                if (charge == null || deleted.getOrDefault(id, false)) {
                    sendHtml(exchange, 404, page("Fatura inexistente", "<p>Fatura inexistente.</p>"));
                    return;
                }
                status = chargeStatus.get(id);
                value = chargeValue.get(id);
            }
            var paid = "CONFIRMED".equals(status) || "RECEIVED".equals(status);
            var body = new StringBuilder()
                    .append("<p>Valor: <strong>").append(html(brl(value))).append("</strong></p>")
                    .append("<p>Vencimento: ").append(html(charge.dueDate())).append("</p>");
            if (paid) {
                body.append("<p><strong>Fatura paga</strong></p>");
            } else {
                body.append("<form method=\"post\" action=\"/i/").append(html(id)).append("/pay\">")
                        .append("<button type=\"submit\" style=\"padding:8px 16px\">Pagar</button></form>");
            }
            sendHtml(exchange, 200, page("Fatura " + id, body.toString()));
            return;
        }
        if (method.equals("POST") && id.endsWith("/pay") && id.indexOf('/') == id.length() - "/pay".length()) {
            id = id.substring(0, id.length() - "/pay".length());
            boolean alreadyPaid;
            synchronized (this) {
                var charge = charges.get(id);
                if (charge == null || deleted.getOrDefault(id, false)) {
                    sendHtml(exchange, 404, page("Fatura inexistente", "<p>Fatura inexistente.</p>"));
                    return;
                }
                var status = chargeStatus.get(id);
                alreadyPaid = "CONFIRMED".equals(status) || "RECEIVED".equals(status);
            }
            // o mesmo efeito de /__stub/payments/{id}/pay; um segundo envio do formulário não repete o aviso
            if (!alreadyPaid) {
                try {
                    pay(id);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            exchange.getResponseHeaders().set("Location", "/i/" + id);
            exchange.sendResponseHeaders(303, -1);
            return;
        }
        sendHtml(exchange, 404, page("Fatura inexistente", "<p>Fatura inexistente.</p>"));
    }

    private static String page(String title, String body) {
        return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>" + html(title) + "</title></head>"
                + "<body style=\"font-family:sans-serif;max-width:480px;margin:32px auto;padding:0 16px\">"
                + "<p style=\"color:#666\">Stub do Asaas (ambiente local)</p>"
                + "<h1>" + html(title) + "</h1>" + body + "</body></html>";
    }

    /** "50.00" -> "R$ 50,00" (sem separador de milhar: o stub só exibe). */
    private static String brl(BigDecimal value) {
        return value == null ? "" : "R$ " + value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                .replace('.', ',');
    }

    private static String html(String text) {
        if (text == null) {
            return "";
        }
        var out = new StringBuilder(text.length());
        for (var c : text.toCharArray()) {
            switch (c) {
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static void sendHtml(HttpExchange exchange, int status, String html) throws IOException {
        var bytes = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private synchronized Fault takeFault(String route) {
        for (var it = faults.iterator(); it.hasNext(); ) {
            var fault = it.next();
            if (route.startsWith(fault.route())) {
                it.remove();
                return fault;
            }
        }
        return null;
    }

    private synchronized ObjectNode chargeJson(Charge c) {
        var node = JSON.createObjectNode();
        node.put("id", c.id());
        node.put("customer", c.customer());
        node.put("value", chargeValue.get(c.id()));
        node.put("billingType", c.billingType());
        node.put("dueDate", c.dueDate());
        node.put("status", chargeStatus.get(c.id()));
        node.put("externalReference", c.externalReference());
        node.put("invoiceUrl", c.invoiceUrl());
        return node;
    }

    /** Identificadores únicos mesmo entre reinícios do stub, como os do Asaas: o banco de Pagamentos sobrevive a eles. */
    private static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static Result list(tools.jackson.databind.node.ArrayNode data) {
        var body = JSON.createObjectNode();
        body.put("object", "list");
        body.put("hasMore", false);
        body.put("totalCount", data.size());
        body.set("data", data);
        return new Result(200, body);
    }

    private static JsonNode error(String code) {
        var body = JSON.createObjectNode();
        body.putArray("errors").addObject().put("code", code).put("description", code);
        return body;
    }

    private static Map<String, String> query(HttpExchange exchange) {
        var result = new HashMap<String, String>();
        var raw = exchange.getRequestURI().getRawQuery();
        if (raw != null) {
            for (var pair : raw.split("&")) {
                var i = pair.indexOf('=');
                if (i > 0) {
                    result.put(URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                            URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
                }
            }
        }
        return result;
    }

    private static void send(HttpExchange exchange, int status, JsonNode body) throws IOException {
        var bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
