package eventhub.core.event;

import java.util.ArrayList;
import java.util.List;

import eventhub.common.web.ProblemException.FieldError;

final class EventValidator {

    private EventValidator() {
    }

    static List<FieldError> validate(EventInput in) {
        var errors = new ArrayList<FieldError>();
        if (in.title() == null || in.title().isBlank() || in.title().length() > 200) {
            errors.add(new FieldError("title", "Obrigatório, de 1 a 200 caracteres"));
        }
        if (in.description() == null || in.description().isBlank() || in.description().length() > 5000) {
            errors.add(new FieldError("description", "Obrigatória, de 1 a 5000 caracteres"));
        }
        if (in.startsAt() == null) {
            errors.add(new FieldError("startsAt", "Obrigatório"));
        }
        if (in.endsAt() == null) {
            errors.add(new FieldError("endsAt", "Obrigatório"));
        } else if (in.startsAt() != null && !in.endsAt().isAfter(in.startsAt())) {
            errors.add(new FieldError("endsAt", "Deve ser posterior a startsAt"));
        }
        return errors;
    }
}
