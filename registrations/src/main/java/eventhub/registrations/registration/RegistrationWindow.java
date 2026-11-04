package eventhub.registrations.registration;

import java.time.Instant;

/** Janela de inscrição `[abertura, encerramento)` pelo relógio do servidor, sem tolerância (FR-003). */
final class RegistrationWindow {

    enum State { NOT_OPEN, OPEN, CLOSED }

    private RegistrationWindow() {
    }

    static State at(Instant now, Instant opensAt, Instant closesAt) {
        if (now.isBefore(opensAt)) {
            return State.NOT_OPEN;
        }
        if (!now.isBefore(closesAt)) {
            return State.CLOSED;
        }
        return State.OPEN;
    }
}
