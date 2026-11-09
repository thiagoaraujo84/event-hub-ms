package eventhub.core.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class VisibilityIT extends EventFixtures {

    @Test
    void draftIsHiddenFromNonMembersWithSameResponseAsMissingId() {
        var draft = createEvent("organizer", DEMO, "Rascunho");
        var activity = createActivity("organizer", draft, "A");
        for (var user : new String[] {"participant", "admin", "organizer2"}) {
            var hidden = call("GET", "/api/events/" + draft, token(user), null);
            var missing = call("GET", "/api/events/" + UUID.randomUUID(), token(user), null);
            assertThat(hidden.status()).as(user).isEqualTo(404);
            assertThat(hidden.json().get("type")).isEqualTo(missing.json().get("type"));
            assertThat(hidden.json().get("title")).isEqualTo(missing.json().get("title"));
            assertThat(call("GET", "/api/activities/" + activity, token(user), null).status()).as(user).isEqualTo(404);
            assertThat(call("GET", "/api/events/" + draft + "/activities", token(user), null).status()).as(user).isEqualTo(404);
        }
    }

    @Test
    void memberSeesEveryState() {
        var published = createPublishedEvent("organizer", DEMO, "Pub");
        var draft = createEvent("organizer", DEMO, "Rasc");
        var a1 = createActivity("organizer", published, "A1");
        call("POST", "/api/activities/" + a1 + "/publish", token("organizer"), null);
        var a2 = createActivity("organizer", published, "A2");

        var events = call("GET", "/api/organizations/" + DEMO + "/events", token("organizer"), null);
        assertThat(events.status()).isEqualTo(200);
        assertThat(events.json().size()).isEqualTo(2);
        assertThat(call("GET", "/api/events/" + draft, token("organizer"), null).status()).isEqualTo(200);
        assertThat(call("GET", "/api/events/" + published + "/activities", token("organizer"), null).json().size()).isEqualTo(2);
        assertThat(call("GET", "/api/activities/" + a2, token("organizer"), null).status()).isEqualTo(200);

        // não membro vê só as publicadas do evento publicado
        assertThat(call("GET", "/api/events/" + published + "/activities", token("participant"), null).json().size()).isEqualTo(1);
        assertThat(call("GET", "/api/activities/" + a2, token("participant"), null).status()).isEqualTo(404);
    }

    @Test
    void otherOrganizationDraftIs404ForOrganizer2() {
        var draft = createEvent("organizer", DEMO, "Rasc");
        assertThat(call("GET", "/api/events/" + draft, token("organizer2"), null).status()).isEqualTo(404);
        assertThat(call("GET", "/api/organizations/" + DEMO + "/events", token("organizer2"), null).status()).isEqualTo(403);
    }
}
