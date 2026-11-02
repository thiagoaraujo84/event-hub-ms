package eventhub.core.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import eventhub.core.support.ContractValidators;

class PublicQueryIT extends EventFixtures {

    private List<String> ids(String path, String user, String field) {
        var res = call("GET", path, token(user), null);
        assertThat(res.status()).isEqualTo(200);
        ContractValidators.assertValidResponse("GET", path, 200, "application/json", res.body());
        var out = new ArrayList<String>();
        res.json().forEach(n -> out.add(n.get(field).asString()));
        return out;
    }

    @Test
    void listsOnlyPublishedEventsAndActivities() {
        var published = createPublishedEvent("organizer", DEMO, "Publicado");
        var draft = createEvent("organizer", DEMO, "Rascunho");
        var pubActivity = createActivity("organizer", published, "A1");
        call("POST", "/api/activities/" + pubActivity + "/publish", token("organizer"), null);
        createActivity("organizer", published, "A2 rascunho");
        createActivity("organizer", draft, "A3 em evento rascunho");

        assertThat(ids("/api/events", "participant", "eventId")).containsExactly(published);
        assertThat(ids("/api/activities?eventId=" + published, "participant", "activityId")).containsExactly(pubActivity);
        assertThat(ids("/api/activities", "participant", "activityId")).containsExactly(pubActivity);

        var res = call("GET", "/api/activities", token("participant"), null);
        var a = res.json().get(0);
        assertThat(a.propertyNames()).contains("startsAt", "price", "capacity", "registrationOpensAt",
                "registrationClosesAt", "waitlistEnabled");
    }

    @Test
    void eventsAreOrderedByStart() {
        var later = createEvent("organizer", DEMO, "Depois");
        jdbc.sql("UPDATE event SET starts_at = starts_at + interval '30 days', ends_at = ends_at + interval '30 days' WHERE id = ?::uuid")
                .param(later).update();
        var sooner = createEvent("organizer", DEMO, "Antes");
        call("POST", "/api/events/" + later + "/publish", token("organizer"), null);
        call("POST", "/api/events/" + sooner + "/publish", token("organizer"), null);
        assertThat(ids("/api/events", "participant", "eventId")).containsExactly(sooner, later);
    }
}
