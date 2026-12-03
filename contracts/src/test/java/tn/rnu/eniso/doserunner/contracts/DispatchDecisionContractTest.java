package tn.rnu.eniso.doserunner.contracts;

import org.apache.avro.Schema;
import org.apache.avro.SchemaNormalization;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class DispatchDecisionContractTest {

    private static final String FINGERPRINT_AGREED_WITH_DISPATCH = "c8299b441b70ea97";

    @Test
    void theSchemaKeepsTheFingerprintAgreedWithDispatch() {
        long fingerprint = SchemaNormalization.parsingFingerprint64(DispatchDecision.getClassSchema());

        assertThat(String.format("%016x", fingerprint)).isEqualTo(FINGERPRINT_AGREED_WITH_DISPATCH);
    }

    @Test
    void anUnknownOutcomeIsTheDefaultSoAReaderFailsClosed() {
        Schema outcome = DispatchDecision.getClassSchema().getField("outcome").schema();

        assertThat(outcome.getEnumDefault()).isEqualTo(DispatchDecisionOutcome.UNKNOWN.name());
        assertThat(DispatchDecision.getClassSchema().getField("outcome").defaultVal()).isEqualTo("UNKNOWN");
    }

    @Test
    void missionRobotAndReasonAreOptionalForATimeout() {
        DispatchDecision timedOut = DispatchDecision.newBuilder().setEventId("e1").setOccurredAt(Instant.EPOCH)
                .setOrderId("o1").setCausationEventId("t1").setOutcome(DispatchDecisionOutcome.TIMED_OUT)
                .setReason("DISPATCH_TIMEOUT").build();

        assertThat(timedOut.getMissionId()).isNull();
        assertThat(timedOut.getRobotId()).isNull();
    }
}
