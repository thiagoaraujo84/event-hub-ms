package eventhub.payments.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import eventhub.payments.support.IntegrationTestBase;

/** FR-015: o cadastro vem do Keycloak real, pela service account `payments-service`, e só vive em memória. */
class PayerProfilesIT extends IntegrationTestBase {

    @Autowired
    PayerProfiles profiles;

    @Test
    void readsTheSeedParticipantProfileWithTheServiceAccount() {
        var profile = profiles.load(PARTICIPANT);

        assertThat(profile.name()).isEqualTo("Paula Participante");
        assertThat(profile.cpfCnpj()).isEqualTo("52998224725");
        assertThat(profile.postalCode()).isEqualTo("01310100");
        assertThat(profile.address()).isEqualTo("Avenida Paulista");
        assertThat(profile.addressNumber()).isEqualTo("1000");
        assertThat(profile.province()).isEqualTo("Bela Vista");
    }

    @Test
    void theProfileNeverPrintsItsData() {
        var text = profiles.load(PARTICIPANT).toString();

        assertThat(text).doesNotContain("Paula", "52998224725", "Paulista", "01310100", "Bela Vista");
    }

    @Test
    void anUnknownUserIsAFailure() {
        assertThatThrownBy(() -> profiles.load(UUID.randomUUID())).isInstanceOf(RuntimeException.class)
                .message().doesNotContain("Paula");
    }
}
