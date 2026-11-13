package eventhub.payments.asaas;

/** Resposta de erro do Asaas, só com o status HTTP e o código de erro do provedor (nunca o corpo nem a mensagem). */
public class AsaasException extends RuntimeException {

    private final int status;

    public AsaasException(int status, String code) {
        super("Asaas respondeu " + status + (code.isEmpty() ? "" : " (" + code + ")"));
        this.status = status;
    }

    public int status() {
        return status;
    }
}
