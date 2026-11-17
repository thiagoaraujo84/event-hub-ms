package eventhub.core.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;

import org.junit.jupiter.api.Test;

import eventhub.core.support.ContractValidators;
import eventhub.core.support.IntegrationTestBase;

class OrganizationControllerIT extends IntegrationTestBase {

    private java.util.List<String> namesFor(String user) {
        var res = call("GET", "/api/me/organizations", token(user), null);
        assertThat(res.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("GET", "/api/me/organizations", 200, "application/json", res.body());
        var names = new ArrayList<String>();
        res.json().forEach(o -> names.add(o.get("name").asString()));
        return names;
    }

    @Test
    void organizerSeesOnlyDemo() {
        assertThat(namesFor("organizer")).containsExactly("Organização Demo");
    }

    @Test
    void organizer2SeesOnlyOther() {
        assertThat(namesFor("organizer2")).containsExactly("Outra Organização");
    }

    @Test
    void userWithoutMembershipGetsEmptyList() {
        assertThat(namesFor("participant")).isEmpty();
        assertThat(namesFor("admin")).isEmpty();
    }
}
