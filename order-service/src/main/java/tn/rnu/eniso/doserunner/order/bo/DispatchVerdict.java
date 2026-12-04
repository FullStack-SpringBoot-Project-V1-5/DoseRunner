package tn.rnu.eniso.doserunner.order.bo;

import tn.rnu.eniso.doserunner.order.dao.DispatchRace;

public record DispatchVerdict(SagaStep step, DispatchRace.Winner winner, Reply reply, String rejectionReason) {

    public enum Reply {
        NONE,
        REUSE_ACCEPTANCE,
        ACCEPTED,
        TIMED_OUT,
        REJECTED
    }

    static DispatchVerdict accepted(SagaStep step) {
        return new DispatchVerdict(step, DispatchRace.Winner.ACCEPTED, Reply.ACCEPTED, null);
    }

    static DispatchVerdict timedOut(SagaStep step) {
        return new DispatchVerdict(step, DispatchRace.Winner.TIMED_OUT, Reply.TIMED_OUT, null);
    }

    static DispatchVerdict rejected(String reason, String because) {
        return new DispatchVerdict(SagaStep.ignored(because), null, Reply.REJECTED, reason);
    }

    static DispatchVerdict reuseAcceptance() {
        return new DispatchVerdict(SagaStep.ignored("the same candidate was already accepted"), null,
                Reply.REUSE_ACCEPTANCE, null);
    }

    static DispatchVerdict withoutReply(SagaStep step) {
        return new DispatchVerdict(step, null, Reply.NONE, null);
    }

    public boolean decidesTheRace() {
        return winner != null;
    }
}
