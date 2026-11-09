package eventhub.registrations.registration;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import eventhub.registrations.web.CurrentUser;
import eventhub.registrations.web.ProblemException;
import eventhub.registrations.web.ProblemException.FieldError;

@RestController
@RequestMapping("/api/registrations")
class RegistrationController {

    private static final Pattern VALID_KEY = Pattern.compile("^[\\x21-\\x7E]{1,100}$");

    record RegistrationRequest(UUID activityId) {
    }

    private final RegistrationService service;
    private final RegistrationRepository repository;

    RegistrationController(RegistrationService service, RegistrationRepository repository) {
        this.service = service;
        this.repository = repository;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Registration> create(@RequestHeader(value = "Idempotency-Key", required = false) String key,
                                        @RequestBody RegistrationRequest request, Authentication authentication) {
        if (key == null || !VALID_KEY.matcher(key).matches()) {
            throw ProblemException.validation(List.of(new FieldError("Idempotency-Key",
                    "Obrigatória, com 1 a 100 caracteres ASCII imprimíveis, sem espaço")));
        }
        if (request.activityId() == null) {
            throw ProblemException.validation(List.of(new FieldError("activityId", "Obrigatório")));
        }
        var user = CurrentUser.from(authentication);
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(user.id(), key, request.activityId()));
    }

    @PostMapping("/{registrationId}/cancel")
    Registration cancel(@PathVariable UUID registrationId, Authentication authentication) {
        return service.cancel(CurrentUser.from(authentication).id(), registrationId);
    }

    @GetMapping
    List<Registration> listMine(Authentication authentication) {
        return repository.listByParticipant(CurrentUser.from(authentication).id());
    }

    @GetMapping("/{registrationId}")
    Registration get(@PathVariable UUID registrationId, Authentication authentication) {
        return repository.findOwned(registrationId, CurrentUser.from(authentication).id())
                .orElseThrow(ProblemException::notFound);
    }
}
