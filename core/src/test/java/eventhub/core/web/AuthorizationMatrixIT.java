package eventhub.core.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import eventhub.core.event.EventFixtures;

class AuthorizationMatrixIT extends EventFixtures {

    private record Op(String method, String path, String body) {
    }

    private java.util.List<Op> writes(String event, String activity) {
        return java.util.List.of(
                new Op("POST", "/api/organizations/" + DEMO + "/events", eventJson("x")),
                new Op("PUT", "/api/events/" + event, eventJson("x")),
                new Op("POST", "/api/events/" + event + "/publish", null),
                new Op("POST", "/api/events/" + event + "/activities", activityJson("x", "1.00", 5)),
                new Op("PUT", "/api/activities/" + activity, activityJson("x", "1.00", 5)),
                new Op("POST", "/api/activities/" + activity + "/publish", null));
    }

    @Test
    void withoutValidTokenEveryWriteIs401() throws Exception {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var activity = createActivity("organizer", event, "A");
        var expired = expiredToken();
        for (var op : writes(event, activity)) {
            for (var token : new String[] {null, "garbage", expired}) {
                assertThat(call(op.method(), op.path(), token, op.body()).status()).as(op.path()).isEqualTo(401);
            }
        }
    }

    @Test
    void participantCannotCreateEvent() {
        assertThat(call("POST", "/api/organizations/" + DEMO + "/events", token("participant"), eventJson("x")).status()).isEqualTo(403);
    }

    @Test
    void organizer2CreateEventInDemoIs403AndInUnknownOrganizationIs404() {
        assertThat(call("POST", "/api/organizations/" + DEMO + "/events", token("organizer2"), eventJson("x")).status()).isEqualTo(403);
        assertThat(call("POST", "/api/organizations/" + UUID.randomUUID() + "/events", token("organizer2"), eventJson("x")).status())
                .isEqualTo(404);
    }

    @Test
    void createActivityByNonMembersDependsOnParentVisibility() {
        var published = createPublishedEvent("organizer", DEMO, "P");
        var draft = createEvent("organizer", DEMO, "D");
        for (var user : new String[] {"participant", "organizer2"}) {
            assertThat(call("POST", "/api/events/" + published + "/activities", token(user), activityJson("x", "1.00", 5)).status())
                    .as(user).isEqualTo(403);
            assertThat(call("POST", "/api/events/" + draft + "/activities", token(user), activityJson("x", "1.00", 5)).status())
                    .as(user).isEqualTo(404);
        }
    }

    @Test
    void nonMembersCannotChangePublishedResourcesAndDoNotSeeDrafts() {
        var event = createPublishedEvent("organizer", DEMO, "E");
        var activity = createActivity("organizer", event, "A");
        call("POST", "/api/activities/" + activity + "/publish", token("organizer"), null);
        var draftEvent = createEvent("organizer", DEMO, "Rascunho");
        var draftActivity = createActivity("organizer", event, "Rascunho");

        for (var user : new String[] {"participant", "admin", "organizer2"}) {
            for (var op : writes(event, activity)) {
                if (op.path().endsWith("/events") || op.path().endsWith("/activities")) {
                    continue; // criações cobertas acima
                }
                assertThat(call(op.method(), op.path(), token(user), op.body()).status()).as(user + " " + op.path()).isEqualTo(403);
            }
            for (var op : writes(draftEvent, draftActivity)) {
                if (op.path().endsWith("/events") || op.path().endsWith("/activities")) {
                    continue;
                }
                assertThat(call(op.method(), op.path(), token(user), op.body()).status()).as(user + " " + op.path()).isEqualTo(404);
            }
        }
        assertThat(jdbc.sql("SELECT title FROM event WHERE id = ?::uuid").param(event).query(String.class).single()).isEqualTo("E");
        assertThat(jdbc.sql("SELECT status FROM event WHERE id = ?::uuid").param(draftEvent).query(String.class).single()).isEqualTo("DRAFT");
        assertThat(jdbc.sql("SELECT status FROM activity WHERE id = ?::uuid").param(draftActivity).query(String.class).single()).isEqualTo("DRAFT");
    }

    @Test
    void tokenWithoutRolesIs403OnPublicQueriesToo() throws Exception {
        var t = tokenWithoutRoles();
        for (var path : new String[] {"/api/events", "/api/activities", "/api/me/organizations"}) {
            assertThat(call("GET", path, t, null).status()).as(path).isEqualTo(403);
        }
    }

    @Test
    void contractDoesNotExposeAdministrationOrCancellation() throws Exception {
        var spec = java.nio.file.Files.readString(java.nio.file.Path.of("..", "contracts", "http", "core.openapi.yaml"));
        var paths = spec.lines().filter(l -> l.matches("^  /\\S+:$")).toList();
        assertThat(paths).isNotEmpty().noneMatch(p -> p.contains("cancel") || p.contains("members"));
        assertThat(spec).doesNotContain("operationId: cancel");
        assertThat(call("POST", "/api/events/" + UUID.randomUUID() + "/cancel", token("organizer"), null).status()).isEqualTo(404);
        assertThat(call("POST", "/api/organizations", token("admin"), "{}").status()).isIn(404, 405);
    }
}
