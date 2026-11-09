package eventhub.core.activity;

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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import eventhub.core.web.CurrentUser;

@RestController
@RequestMapping("/api")
class ActivityController {

    private final ActivityService service;
    private final JsonMapper json;

    ActivityController(ActivityService service, JsonMapper json) {
        this.service = service;
        this.json = json;
    }

    @PostMapping(value = "/events/{eventId}/activities", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> createActivity(@PathVariable UUID eventId, @RequestBody String raw,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication auth) {
        var created = service.create(CurrentUser.from(auth), eventId, json.readValue(raw, ActivityInput.class), key,
                "/api/events/" + eventId + "/activities", raw);
        return ResponseEntity.created(URI.create("/api/activities/" + created.id()))
                .contentType(MediaType.APPLICATION_JSON).body(created.body());
    }

    @PutMapping(value = "/activities/{activityId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Activity updateActivity(@PathVariable UUID activityId, @RequestBody ActivityInput in, Authentication auth) {
        return service.update(CurrentUser.from(auth), activityId, in);
    }

    @GetMapping("/activities/{activityId}")
    Activity getActivity(@PathVariable UUID activityId, Authentication auth) {
        return service.get(CurrentUser.from(auth), activityId);
    }

    @PostMapping("/activities/{activityId}/publish")
    Activity publishActivity(@PathVariable UUID activityId, Authentication auth) {
        return service.publish(CurrentUser.from(auth), activityId);
    }

    @GetMapping("/events/{eventId}/activities")
    List<Activity> listEventActivities(@PathVariable UUID eventId, Authentication auth) {
        return service.listByEvent(CurrentUser.from(auth), eventId);
    }

    @GetMapping("/activities")
    List<Activity> listPublishedActivities(@RequestParam(required = false) UUID eventId) {
        return service.listPublished(eventId);
    }
}
