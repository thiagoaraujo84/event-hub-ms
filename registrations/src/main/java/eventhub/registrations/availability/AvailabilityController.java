package eventhub.registrations.availability;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import eventhub.registrations.web.ProblemException;

/**
 * Disponibilidade lida da réplica local (RF04): capacidade efetiva, ocupação e janela de inscrição. Dado público,
 * sem nenhum dado de participante; pode atrasar em relação ao Núcleo logo após uma alteração.
 */
@RestController
class AvailabilityController {

    record Availability(UUID activityId, int capacity, int reserved, Instant registrationOpensAt,
                        Instant registrationClosesAt) {
    }

    private final JdbcClient jdbc;

    AvailabilityController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/activities/{activityId}/availability")
    Availability get(@PathVariable UUID activityId) {
        return jdbc.sql("""
                SELECT activity_id, capacity, reserved, registration_opens_at, registration_closes_at
                FROM activity_capacity WHERE activity_id = :id
                """)
                .param("id", activityId)
                .query((rs, n) -> new Availability(rs.getObject("activity_id", UUID.class), rs.getInt("capacity"),
                        rs.getInt("reserved"), rs.getObject("registration_opens_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("registration_closes_at", OffsetDateTime.class).toInstant()))
                .optional().orElseThrow(ProblemException::notFound);
    }
}
