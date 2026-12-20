package tn.rnu.eniso.doserunner.order.bo;

import java.util.OptionalInt;

public record AbortVerdict(SagaStep step, OptionalInt abortedAttempt, OptionalInt openedAttempt) {

    static AbortVerdict ignored(SagaStep step) {
        return new AbortVerdict(step, OptionalInt.empty(), OptionalInt.empty());
    }
}
