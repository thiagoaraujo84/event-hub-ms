package eventhub.core.event;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import eventhub.core.web.CurrentUser;

@RestController
@RequestMapping("/api")
class EventController {

    private final EventService service;
    private final JsonMapper json;

    EventController(EventService service, JsonMapper json) {
        this.service = service;
        this.json = json;
    }

    @PostMapping(value = "/organizations/{organizationId}/events", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> createEvent(@PathVariable UUID organizationId, @RequestBody String raw,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication auth) {
        var created = service.create(CurrentUser.from(auth), organizationId, json.readValue(raw, EventInput.class), key,
                "/api/organizations/" + organizationId + "/events", raw);
        return ResponseEntity.created(URI.create("/api/events/" + created.id()))
                .contentType(MediaType.APPLICATION_JSON).body(created.body());
    }

    @PutMapping(value = "/events/{eventId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Event updateEvent(@PathVariable UUID eventId, @RequestBody EventInput in, Authentication auth) {
        return service.update(CurrentUser.from(auth), eventId, in);
    }

    @GetMapping("/events/{eventId}")
    Event getEvent(@PathVariable UUID eventId, Authentication auth) {
        return service.get(CurrentUser.from(auth), eventId);
    }

    @PostMapping("/events/{eventId}/publish")
    Event publishEvent(@PathVariable UUID eventId, Authentication auth) {
        return service.publish(CurrentUser.from(auth), eventId);
    }

    @GetMapping("/organizations/{organizationId}/events")
    List<Event> listOrganizationEvents(@PathVariable UUID organizationId, Authentication auth) {
        return service.listByOrganization(CurrentUser.from(auth), organizationId);
    }

    @GetMapping("/events")
    List<Event> listPublishedEvents() {
        return service.listPublished();
    }
}
