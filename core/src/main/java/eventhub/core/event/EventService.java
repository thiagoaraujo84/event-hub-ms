package eventhub.core.event;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import eventhub.common.outbox.OutboxWriter;
import eventhub.common.web.ProblemException.FieldError;
import eventhub.common.web.ProblemException;
import eventhub.core.idempotency.IdempotencyService;
import eventhub.core.organization.OrganizationAccess;
import eventhub.core.organization.OrganizationRepository;
import eventhub.core.web.CurrentUser;

@Service
public class EventService {

    private static final Logger log = LoggerFactory.getLogger(EventService.class);

    public record Created(UUID id, String body) {
    }

    private final EventRepository events;
    private final OrganizationRepository organizations;
    private final OrganizationAccess access;
    private final OutboxWriter outbox;
    private final IdempotencyService idempotency;
    private final JsonMapper json;

    EventService(EventRepository events, OrganizationRepository organizations, OrganizationAccess access,
                 OutboxWriter outbox, IdempotencyService idempotency, JsonMapper json) {
        this.events = events;
        this.organizations = organizations;
        this.access = access;
        this.outbox = outbox;
        this.idempotency = idempotency;
        this.json = json;
    }

    @Transactional
    public Created create(CurrentUser user, UUID organizationId, EventInput in, String key, String path, String rawBody) {
        if (!organizations.exists(organizationId)) {
            throw ProblemException.notFound();
        }
        if (!user.organizer() || !access.isMember(organizationId, user)) {
            throw ProblemException.forbidden();
        }
        var errors = EventValidator.validate(in);
        if (!errors.isEmpty()) {
            throw ProblemException.validation(errors);
        }
        var id = UUID.randomUUID();
        var replay = idempotency.begin(user.id(), key, "POST", path, rawBody, id);
        if (replay.isPresent()) {
            return new Created(replay.get().resourceId(), replay.get().responseBody());
        }
        var created = events.insert(id, organizationId, in).event();
        var body = json.writeValueAsString(created);
        if (key != null) {
            idempotency.complete(user.id(), key, body);
        }
        return new Created(id, body);
    }

    @Transactional
    public Event update(CurrentUser user, UUID eventId, EventInput in) {
        var row = locked(user, eventId);
        if (row.event().status() == EventStatus.CANCELLED) {
            throw new ProblemException(HttpStatus.CONFLICT, "event-cancelled", "Evento cancelado");
        }
        var errors = EventValidator.validate(in);
        if (!errors.isEmpty()) {
            throw ProblemException.validation(errors);
        }
        if (events.countActivitiesOutside(eventId, in.startsAt(), in.endsAt()) > 0) {
            throw new ProblemException(HttpStatus.BAD_REQUEST, "event-period-conflict",
                    "O período deve conter as atividades não canceladas", List.of(
                            new FieldError("startsAt", "Há atividade que começa antes do novo período ou termina depois dele"),
                            new FieldError("endsAt", "Há atividade que começa antes do novo período ou termina depois dele")));
        }
        return events.update(eventId, in).event();
    }

    @Transactional
    public Event publish(CurrentUser user, UUID eventId) {
        var row = locked(user, eventId);
        switch (row.event().status()) {
            case CANCELLED -> throw new ProblemException(HttpStatus.CONFLICT, "event-cancelled", "Evento cancelado");
            case PUBLISHED -> {
                return row.event();
            }
            case DRAFT -> {
            }
        }
        Optional<EventRepository.Row> published = events.publish(eventId);
        var done = published.orElseThrow();
        outbox.write("event.published.v1", eventId.toString(), done.version(),
                Map.<String, Object>of("eventId", eventId.toString(), "organizationId", done.event().organizationId().toString()));
        log.info("Evento publicado: eventId={}", eventId);
        return done.event();
    }

    @Transactional(readOnly = true)
    public Event get(CurrentUser user, UUID eventId) {
        var row = events.find(eventId).orElseThrow(ProblemException::notFound);
        access.requireVisible(row.event().organizationId(), row.event().status() == EventStatus.PUBLISHED, user);
        return row.event();
    }

    @Transactional(readOnly = true)
    public List<Event> listByOrganization(CurrentUser user, UUID organizationId) {
        if (!organizations.exists(organizationId)) {
            throw ProblemException.notFound();
        }
        if (!access.isMember(organizationId, user)) {
            throw ProblemException.forbidden();
        }
        return events.findByOrganization(organizationId).stream().map(EventRepository.Row::event).toList();
    }

    @Transactional(readOnly = true)
    public List<Event> listPublished() {
        return events.findPublished().stream().map(EventRepository.Row::event).toList();
    }

    private EventRepository.Row locked(CurrentUser user, UUID eventId) {
        var row = events.findForUpdate(eventId).orElseThrow(ProblemException::notFound);
        access.requireWritable(row.event().organizationId(), row.event().status() == EventStatus.PUBLISHED, user);
        return row;
    }
}
