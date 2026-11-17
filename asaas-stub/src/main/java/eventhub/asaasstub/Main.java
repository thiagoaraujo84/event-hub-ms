package eventhub.asaasstub;

/**
 * Stub do Asaas no Compose: `STUB_PORT` (8090), `STUB_API_KEY`, `STUB_WEBHOOK_URL`, `STUB_WEBHOOK_TOKEN` e, opcional,
 * `STUB_PUBLIC_URL` (base do link de fatura vista pelo navegador, S14 research R6).
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        var port = Integer.parseInt(System.getenv().getOrDefault("STUB_PORT", "8090"));
        var stub = AsaasStub.start(port, required("STUB_API_KEY"), required("STUB_WEBHOOK_URL"),
                required("STUB_WEBHOOK_TOKEN"), System.getenv("STUB_PUBLIC_URL"));
        System.out.println("asaas-stub ouvindo na porta " + port);
        Runtime.getRuntime().addShutdownHook(new Thread(stub::stop));
        Thread.currentThread().join();
    }

    private static String required(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Variável obrigatória ausente: " + name);
        }
        return value;
    }
}
