package tn.rnu.eniso.doserunner.order.facade;

import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.util.UUID;

final class SagaEventIds {

    private SagaEventIds() {
    }

    static UUID canonical(String eventType, String field, String value) {
        UUID parsed = parseOrNull(value);
        if (parsed == null || !parsed.toString().equals(value)) {
            throw new SagaEventRejectedException(eventType, null, field + " '" + value + "' is not a canonical UUID");
        }
        return parsed;
    }

    private static UUID parseOrNull(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }
}
