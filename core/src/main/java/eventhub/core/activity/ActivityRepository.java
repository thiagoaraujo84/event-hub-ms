package eventhub.core.activity;

import static eventhub.core.event.EventRepository.instant;
import static eventhub.core.event.EventRepository.utc;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ActivityRepository {

    /** Atividade mais a versão do agregado (aggregateVersion da outbox). */
    public record Row(Activity activity, long version) {
    }

    private static final String COLUMNS = """
            a.id, a.event_id, e.organization_id, a.title, a.starts_at, a.ends_at, a.price, a.capacity,
            a.registration_opens_at, a.registration_closes_at, a.waitlist_enabled, a.status, a.published_at, a.version""";

    private final JdbcClient jdbc;

    ActivityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        return new Row(new Activity(rs.getObject("id", UUID.class), rs.getObject("event_id", UUID.class),
                rs.getObject("organization_id", UUID.class), rs.getString("title"), instant(rs, "starts_at"),
                instant(rs, "ends_at"), rs.getBigDecimal("price").setScale(2).toPlainString(), rs.getInt("capacity"),
                instant(rs, "registration_opens_at"), instant(rs, "registration_closes_at"),
                rs.getBoolean("waitlist_enabled"), ActivityStatus.valueOf(rs.getString("status")),
                instant(rs, "published_at")), rs.getLong("version"));
    }

    private static final String FROM = " FROM activity a JOIN event e ON e.id = a.event_id ";

    public Row insert(UUID id, UUID eventId, ActivityInput in) {
        jdbc.sql("""
                INSERT INTO activity (id, event_id, title, starts_at, ends_at, price, capacity, registration_opens_at,
                    registration_closes_at, waitlist_enabled, status)
                VALUES (:id, :eventId, :title, :startsAt, :endsAt, :price, :capacity, :opens, :closes, :waitlist, 'DRAFT')
                """)
                .param("id", id).param("eventId", eventId).param("title", in.title())
                .param("startsAt", utc(in.startsAt())).param("endsAt", utc(in.endsAt()))
                .param("price", new BigDecimal(in.price())).param("capacity", in.capacity())
                .param("opens", utc(in.registrationOpensAt())).param("closes", utc(in.registrationClosesAt()))
                .param("waitlist", in.waitlistEnabled()).update();
        return find(id).orElseThrow();
    }

    public Row update(UUID id, ActivityInput in) {
        jdbc.sql("""
                UPDATE activity SET title = :title, starts_at = :startsAt, ends_at = :endsAt, price = :price,
                    capacity = :capacity, registration_opens_at = :opens, registration_closes_at = :closes,
                    waitlist_enabled = :waitlist, version = version + 1, updated_at = now()
                WHERE id = :id
                """)
                .param("id", id).param("title", in.title())
                .param("startsAt", utc(in.startsAt())).param("endsAt", utc(in.endsAt()))
                .param("price", new BigDecimal(in.price())).param("capacity", in.capacity())
                .param("opens", utc(in.registrationOpensAt())).param("closes", utc(in.registrationClosesAt()))
                .param("waitlist", in.waitlistEnabled()).update();
        return find(id).orElseThrow();
    }

    /** Só um pedido concorrente transita DRAFT → PUBLISHED. */
    public Optional<Row> publish(UUID id) {
        var n = jdbc.sql("UPDATE activity SET status = 'PUBLISHED', published_at = now(), version = version + 1,"
                + " updated_at = now() WHERE id = :id AND status = 'DRAFT'").param("id", id).update();
        return n == 1 ? find(id) : Optional.empty();
    }

    public Optional<Row> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + "WHERE a.id = :id").param("id", id)
                .query(ActivityRepository::map).optional();
    }

    public Optional<Row> findForUpdate(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + "WHERE a.id = :id FOR UPDATE OF a").param("id", id)
                .query(ActivityRepository::map).optional();
    }

    public List<Row> findByEvent(UUID eventId, boolean onlyPublished) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + "WHERE a.event_id = :id"
                        + (onlyPublished ? " AND a.status = 'PUBLISHED'" : "") + " ORDER BY a.starts_at, a.id")
                .param("id", eventId).query(ActivityRepository::map).list();
    }

    /** ponytail: sem paginação, cursor quando o volume exigir. */
    public List<Row> findPublished(UUID eventId) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + "WHERE a.status = 'PUBLISHED' AND e.status = 'PUBLISHED'"
                        + " AND (CAST(:eventId AS uuid) IS NULL OR a.event_id = CAST(:eventId AS uuid))"
                        + " ORDER BY a.starts_at, a.id")
                .param("eventId", eventId, java.sql.Types.OTHER).query(ActivityRepository::map).list();
    }
}
