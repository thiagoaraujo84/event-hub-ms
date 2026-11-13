package eventhub.payments.asaas;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** FR-032: Pagamentos não sobe apontando para o Asaas de produção nem com token de webhook fraco. */
class AsaasProductionGuardTest {

    private static final String TOKEN = "a".repeat(32);

    @Test
    void theProductionHostIsRefused() {
        assertThatThrownBy(() -> AsaasProductionGuard.check("https://api.asaas.com/v3", TOKEN))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("produção");
        assertThatThrownBy(() -> AsaasProductionGuard.check("https://API.ASAAS.COM/v3/", TOKEN))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void sandboxAndStubAreAccepted() {
        assertThatCode(() -> AsaasProductionGuard.check("https://api-sandbox.asaas.com/v3", TOKEN)).doesNotThrowAnyException();
        assertThatCode(() -> AsaasProductionGuard.check("http://asaas-stub:8090/v3", TOKEN)).doesNotThrowAnyException();
    }

    @Test
    void anEmptyOrShortWebhookTokenIsRefused() {
        assertThatThrownBy(() -> AsaasProductionGuard.check("http://asaas-stub:8090/v3", ""))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("32");
        assertThatThrownBy(() -> AsaasProductionGuard.check("http://asaas-stub:8090/v3", "a".repeat(31)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AsaasProductionGuard.check("http://asaas-stub:8090/v3", null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theErrorNeverRepeatsTheToken() {
        var weak = "segredo-curto";
        assertThatThrownBy(() -> AsaasProductionGuard.check("http://asaas-stub:8090/v3", weak))
                .message().doesNotContain(weak);
    }
}
