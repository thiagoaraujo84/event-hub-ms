package eventhub.core.event;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class EventRepository {

    /** Evento mais a versão do agregado (aggregateVersion da outbox). */
    public record Row(Event event, long version) {
    }

    private static final String COLUMNS = "id, organization_id, title, description, starts_at, ends_at, status, published_at, version";

    private final JdbcClient jdbc;

    EventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public static OffsetDateTime utc(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    public static Instant instant(ResultSet rs, String col) throws SQLException {
        var v = rs.getObject(col, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        return new Row(new Event(rs.getObject("id", UUID.class), rs.getObject("organization_id", UUID.class),
                rs.getString("title"), rs.getString("description"), instant(rs, "starts_at"), instant(rs, "ends_at"),
                EventStatus.valueOf(rs.getString("status")), instant(rs, "published_at")), rs.getLong("version"));
    }

    public Row insert(UUID id, UUID organizationId, EventInput in) {
        return jdbc.sql("INSERT INTO event (id, organization_id, title, description, starts_at, ends_at, status)"
                        + " VALUES (:id, :org, :title, :description, :startsAt, :endsAt, 'DRAFT') RETURNING " + COLUMNS)
                .param("id", id).param("org", organizationId).param("title", in.title())
                .param("description", in.description()).param("startsAt", utc(in.startsAt()))
                .param("endsAt", utc(in.endsAt())).query(EventRepository::map).single();
    }

    public Row update(UUID id, EventInput in) {
        return jdbc.sql("UPDATE event SET title = :title, description = :description, starts_at = :startsAt,"
                        + " ends_at = :endsAt, version = version + 1, updated_at = now() WHERE id = :id RETURNING " + COLUMNS)
                .param("id", id).param("title", in.title()).param("description", in.description())
                .param("startsAt", utc(in.startsAt())).param("endsAt", utc(in.endsAt()))
                .query(EventRepository::map).single();
    }

    /** Só um pedido concorrente transita DRAFT → PUBLISHED. */
    public Optional<Row> publish(UUID id) {
        return jdbc.sql("UPDATE event SET status = 'PUBLISHED', published_at = now(), version = version + 1,"
                        + " updated_at = now() WHERE id = :id AND status = 'DRAFT' RETURNING " + COLUMNS)
                .param("id", id).query(EventRepository::map).optional();
    }

    public Optional<Row> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event WHERE id = :id").param("id", id)
                .query(EventRepository::map).optional();
    }

    public Optional<Row> findForUpdate(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event WHERE id = :id FOR UPDATE").param("id", id)
                .query(EventRepository::map).optional();
    }

    public Optional<Row> findForShare(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event WHERE id = :id FOR SHARE").param("id", id)
                .query(EventRepository::map).optional();
    }

    public List<Row> findByOrganization(UUID organizationId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event WHERE organization_id = :org ORDER BY starts_at, id")
                .param("org", organizationId).query(EventRepository::map).list();
    }

    /** ponytail: sem paginação, cursor quando o volume exigir. */
    public List<Row> findPublished() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event WHERE status = 'PUBLISHED' ORDER BY starts_at, id")
                .query(EventRepository::map).list();
    }

    /** Atividades não canceladas que ficariam fora do novo período. */
    public long countActivitiesOutside(UUID eventId, Instant startsAt, Instant endsAt) {
        return jdbc.sql("SELECT count(*) FROM activity WHERE event_id = :id AND status <> 'CANCELLED'"
                        + " AND (starts_at < :startsAt OR ends_at > :endsAt)")
                .param("id", eventId).param("startsAt", utc(startsAt)).param("endsAt", utc(endsAt))
                .query(Long.class).single();
    }
}
