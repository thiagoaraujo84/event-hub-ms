package eventhub.registrations.availability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.registrations.support.ContractValidators;
import eventhub.registrations.support.IntegrationTestBase;

class AvailabilityIT extends IntegrationTestBase {

    private Response availability(String token, Object activityId) {
        return call("GET", "/api/activities/" + activityId + "/availability", token, null);
    }

    @Test
    void anyOfTheThreeRolesSeesCapacityOccupancyAndWindowAndNothingElse() {
        var activity = replicateActivity(7, "0.00");
        for (var user : new String[] {"participant", "organizer", "admin"}) {
            var res = availability(token(user), activity);
            assertThat(res.status()).as(user).isEqualTo(200);
            ContractValidators.assertValidResponse("GET", "/api/activities/" + activity + "/availability", 200,
                    "application/json", res.body());
            var keys = new HashSet<String>();
            res.json().propertyNames().forEach(keys::add);
            assertThat(keys).containsExactlyInAnyOrder("activityId", "capacity", "reserved", "registrationOpensAt",
                    "registrationClosesAt");
            assertThat(res.json().get("capacity").asInt()).isEqualTo(7);
            assertThat(res.json().get("reserved").asInt()).isZero();
        }
    }

    @Test
    void occupancyRisesAfterARegistration() {
        var activity = replicateActivity(7, "0.00");
        call("POST", "/api/registrations", token("participant"), "{\"activityId\":\"" + activity + "\"}",
                "Idempotency-Key", "k-1");
        assertThat(availability(token("participant"), activity).json().get("reserved").asInt()).isEqualTo(1);
    }

    @Test
    void theAvailabilityFollowsALaterUpdateOfTheCapacity() {
        var activity = replicateActivity(7, "0.00");
        publishActivity("activity.updated.v1", activity, 20, "0.00", hoursAgo(1), inDays(1), 2);
        assertThat(availability(token("participant"), activity).json().get("capacity").asInt()).isEqualTo(20);
    }

    @Test
    void unknownActivityIs404AndANonUuidIs400() {
        var unknown = availability(token("participant"), UUID.randomUUID());
        assertThat(unknown.status()).isEqualTo(404);
        ContractValidators.assertValidResponse("GET", "/api/activities/" + UUID.randomUUID() + "/availability", 404,
                "application/problem+json", unknown.body());
        var bad = availability(token("participant"), "nao-e-uuid");
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.json().get("type").asString()).endsWith("/validation");
    }
}
