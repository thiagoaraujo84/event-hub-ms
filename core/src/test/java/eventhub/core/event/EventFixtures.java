package eventhub.core.event;

import java.util.UUID;

import eventhub.core.support.IntegrationTestBase;

/** Dados e chamadas comuns aos testes de evento e atividade. */
public abstract class EventFixtures extends IntegrationTestBase {

    protected static final String DEMO = "10000000-0000-4000-8000-000000000001";
    protected static final String OTHER = "10000000-0000-4000-8000-000000000002";

    protected static String eventJson(String title) {
        return """
                {"title":"%s","description":"Descrição","startsAt":"2027-03-10T09:00:00Z","endsAt":"2027-03-12T18:00:00Z"}
                """.formatted(title);
    }

    protected String createEvent(String user, String org, String title) {
        var res = call("POST", "/api/organizations/" + org + "/events", token(user), eventJson(title));
        if (res.status() != 201) {
            throw new IllegalStateException("createEvent " + res.status() + " " + res.body());
        }
        return res.json().get("eventId").asString();
    }

    protected String createPublishedEvent(String user, String org, String title) {
        var id = createEvent(user, org, title);
        call("POST", "/api/events/" + id + "/publish", token(user), null);
        return id;
    }

    protected void forceStatus(String table, String id, String status) {
        jdbc.sql("UPDATE " + table + " SET status = ? WHERE id = ?").params(status, UUID.fromString(id)).update();
    }

    protected void insertActivity(String eventId, String startsAt, String endsAt, String status) {
        jdbc.sql("""
                INSERT INTO activity (id, event_id, title, starts_at, ends_at, price, capacity,
                    registration_opens_at, registration_closes_at, waitlist_enabled, status)
                VALUES (?, ?, 'A', CAST(? AS timestamptz), CAST(? AS timestamptz), 0, 10,
                    '2027-01-01T00:00:00Z', CAST(? AS timestamptz), false, ?)
                """).params(UUID.randomUUID(), UUID.fromString(eventId), startsAt, endsAt, startsAt, status).update();
    }

    protected static String activityJson(String title, String price, int capacity) {
        return """
                {"title":"%s","startsAt":"2027-03-11T10:00:00Z","endsAt":"2027-03-11T12:00:00Z","price":"%s",
                 "capacity":%d,"registrationOpensAt":"2027-01-01T00:00:00Z","registrationClosesAt":"2027-03-10T00:00:00Z",
                 "waitlistEnabled":false}
                """.formatted(title, price, capacity);
    }

    protected String createActivity(String user, String eventId, String title) {
        var res = call("POST", "/api/events/" + eventId + "/activities", token(user), activityJson(title, "25.50", 30));
        if (res.status() != 201) {
            throw new IllegalStateException("createActivity " + res.status() + " " + res.body());
        }
        return res.json().get("activityId").asString();
    }
}
