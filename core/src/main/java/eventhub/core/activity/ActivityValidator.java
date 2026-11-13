package eventhub.core.activity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import eventhub.common.web.ProblemException.FieldError;

final class ActivityValidator {

    private static final Pattern PRICE = Pattern.compile("^\\d{1,7}\\.\\d{2}$");

    private ActivityValidator() {
    }

    static List<FieldError> validate(ActivityInput in, Instant eventStartsAt, Instant eventEndsAt) {
        var errors = new ArrayList<FieldError>();
        if (in.title() == null || in.title().isBlank() || in.title().length() > 200) {
            errors.add(new FieldError("title", "Obrigatório, de 1 a 200 caracteres"));
        }
        if (in.startsAt() == null) {
            errors.add(new FieldError("startsAt", "Obrigatório"));
        } else if (in.startsAt().isBefore(eventStartsAt)) {
            errors.add(new FieldError("startsAt", "Não pode ser anterior ao início do evento"));
        }
        if (in.endsAt() == null) {
            errors.add(new FieldError("endsAt", "Obrigatório"));
        } else if (in.startsAt() != null && !in.endsAt().isAfter(in.startsAt())) {
            errors.add(new FieldError("endsAt", "Deve ser posterior a startsAt"));
        } else if (in.endsAt().isAfter(eventEndsAt)) {
            errors.add(new FieldError("endsAt", "Não pode ser posterior ao término do evento"));
        }
        if (in.price() == null || !PRICE.matcher(in.price()).matches()) {
            errors.add(new FieldError("price", "Valor em reais com duas casas, maior ou igual a 0 (ex. \"25.50\")"));
        }
        if (in.capacity() == null || in.capacity() < 1) {
            errors.add(new FieldError("capacity", "Deve ser maior ou igual a 1"));
        }
        if (in.waitlistEnabled() == null) {
            errors.add(new FieldError("waitlistEnabled", "Obrigatório"));
        }
        if (in.registrationOpensAt() == null) {
            errors.add(new FieldError("registrationOpensAt", "Obrigatório"));
        }
        if (in.registrationClosesAt() == null) {
            errors.add(new FieldError("registrationClosesAt", "Obrigatório"));
        } else {
            if (in.registrationOpensAt() != null && !in.registrationClosesAt().isAfter(in.registrationOpensAt())) {
                errors.add(new FieldError("registrationClosesAt", "Deve ser posterior a registrationOpensAt"));
            } else if (in.startsAt() != null && in.registrationClosesAt().isAfter(in.startsAt())) {
                errors.add(new FieldError("registrationClosesAt", "Não pode ser posterior a startsAt"));
            }
        }
        return errors;
    }
}
