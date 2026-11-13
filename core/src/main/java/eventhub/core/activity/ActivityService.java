package eventhub.core.activity;

import java.util.LinkedHashMap;
import java.util.List;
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
import eventhub.core.event.EventRepository;
import eventhub.core.event.EventStatus;
import eventhub.core.idempotency.IdempotencyService;
import eventhub.core.organization.OrganizationAccess;
import eventhub.core.web.CurrentUser;

@Service
public class ActivityService {

    private static final Logger log = LoggerFactory.getLogger(ActivityService.class);

    public record Created(UUID id, String body) {
    }

    private final ActivityRepository activities;
    private final EventRepository events;
    private final OrganizationAccess access;
    private final OutboxWriter outbox;
    private final IdempotencyService idempotency;
    private final ActivityEditPolicy editPolicy;
    private final JsonMapper json;

    ActivityService(ActivityRepository activities, EventRepository events, OrganizationAccess access, OutboxWriter outbox,
                    IdempotencyService idempotency, ActivityEditPolicy editPolicy, JsonMapper json) {
        this.activities = activities;
        this.events = events;
        this.access = access;
        this.outbox = outbox;
        this.idempotency = idempotency;
        this.editPolicy = editPolicy;
        this.json = json;
    }

    @Transactional
    public Created create(CurrentUser user, UUID eventId, ActivityInput in, String key, String path, String rawBody) {
        var event = events.findForShare(eventId).orElseThrow(ProblemException::notFound).event();
        access.requireWritable(event.organizationId(), event.status() == EventStatus.PUBLISHED, user);
        if (event.status() == EventStatus.CANCELLED) {
            throw new ProblemException(HttpStatus.CONFLICT, "event-cancelled", "Evento cancelado");
        }
        validate(in, event.startsAt(), event.endsAt());
        var id = UUID.randomUUID();
        var replay = idempotency.begin(user.id(), key, "POST", path, rawBody, id);
        if (replay.isPresent()) {
            return new Created(replay.get().resourceId(), replay.get().responseBody());
        }
        var created = activities.insert(id, eventId, in).activity();
        var body = json.writeValueAsString(created);
        if (key != null) {
            idempotency.complete(user.id(), key, body);
        }
        return new Created(id, body);
    }

    @Transactional
    public Activity update(CurrentUser user, UUID activityId, ActivityInput in) {
        var row = lock(user, activityId);
        var current = row.activity();
        if (current.status() == ActivityStatus.CANCELLED) {
            throw new ProblemException(HttpStatus.CONFLICT, "activity-cancelled", "Atividade cancelada");
        }
        var event = events.find(current.eventId()).orElseThrow().event();
        validate(in, event.startsAt(), event.endsAt());
        var locked = editPolicy.lockedFieldsChanged(current, in);
        if (!locked.isEmpty()) {
            throw new ProblemException(HttpStatus.CONFLICT, "activity-registration-open",
                    "Inscrições já abertas: só capacity e registrationClosesAt podem mudar",
                    locked.stream().map(f -> new FieldError(f, "Campo travado depois da abertura das inscrições")).toList());
        }
        var updated = activities.update(activityId, in);
        if (current.status() == ActivityStatus.PUBLISHED) {
            emit("activity.updated.v1", updated);
        }
        return updated.activity();
    }

    @Transactional
    public Activity publish(CurrentUser user, UUID activityId) {
        var row = lock(user, activityId);
        var current = row.activity();
        if (current.status() == ActivityStatus.CANCELLED) {
            throw new ProblemException(HttpStatus.CONFLICT, "activity-cancelled", "Atividade cancelada");
        }
        if (current.status() == ActivityStatus.PUBLISHED) {
            return current;
        }
        var event = events.find(current.eventId()).orElseThrow().event();
        if (event.status() != EventStatus.PUBLISHED) {
            throw new ProblemException(HttpStatus.CONFLICT, "event-not-published", "O evento ainda não foi publicado");
        }
        var published = activities.publish(activityId).orElseThrow();
        emit("activity.published.v1", published);
        return published.activity();
    }

    @Transactional(readOnly = true)
    public Activity get(CurrentUser user, UUID activityId) {
        var a = activities.find(activityId).orElseThrow(ProblemException::notFound).activity();
        access.requireVisible(a.organizationId(), a.status() == ActivityStatus.PUBLISHED, user);
        return a;
    }

    @Transactional(readOnly = true)
    public List<Activity> listByEvent(CurrentUser user, UUID eventId) {
        var event = events.find(eventId).orElseThrow(ProblemException::notFound).event();
        access.requireVisible(event.organizationId(), event.status() == EventStatus.PUBLISHED, user);
        var member = access.isMember(event.organizationId(), user);
        return activities.findByEvent(eventId, !member).stream().map(ActivityRepository.Row::activity).toList();
    }

    @Transactional(readOnly = true)
    public List<Activity> listPublished(UUID eventId) {
        return activities.findPublished(eventId).stream().map(ActivityRepository.Row::activity).toList();
    }

    /** Ordem fixa de bloqueios: evento (FOR SHARE) e depois atividade (FOR UPDATE), research R5. */
    private ActivityRepository.Row lock(CurrentUser user, UUID activityId) {
        var eventId = activities.find(activityId).orElseThrow(ProblemException::notFound).activity().eventId();
        var event = events.findForShare(eventId).orElseThrow(ProblemException::notFound).event();
        var row = activities.findForUpdate(activityId).orElseThrow(ProblemException::notFound);
        access.requireWritable(event.organizationId(), row.activity().status() == ActivityStatus.PUBLISHED, user);
        return row;
    }

    private static void validate(ActivityInput in, java.time.Instant eventStart, java.time.Instant eventEnd) {
        var errors = ActivityValidator.validate(in, eventStart, eventEnd);
        if (!errors.isEmpty()) {
            throw ProblemException.validation(errors);
        }
    }

    private void emit(String type, ActivityRepository.Row row) {
        var a = row.activity();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("activityId", a.activityId().toString());
        payload.put("eventId", a.eventId().toString());
        payload.put("organizationId", a.organizationId().toString());
        payload.put("capacity", a.capacity());
        payload.put("price", a.price());
        payload.put("startsAt", a.startsAt().toString());
        payload.put("endsAt", a.endsAt().toString());
        payload.put("registrationOpensAt", a.registrationOpensAt().toString());
        payload.put("registrationClosesAt", a.registrationClosesAt().toString());
        payload.put("waitlistEnabled", a.waitlistEnabled());
        outbox.write(type, a.activityId().toString(), row.version(), payload);
        log.info("Atividade registrada: type={} activityId={}", type, a.activityId());
    }
}
