package tn.rnu.eniso.doserunner.contracts;

import org.apache.avro.Schema;
import org.apache.avro.SchemaNormalization;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DispatchDecisionContractTest {

    private static final String FINGERPRINT_AGREED_WITH_DISPATCH = "c8299b441b70ea97";

    @BeforeAll
    static void trustTheContractClasses() {
        AvroTrust.install();
    }

    @Test
    void theSchemaKeepsTheFingerprintAgreedWithDispatch() {
        long fingerprint = SchemaNormalization.parsingFingerprint64(DispatchDecision.getClassSchema());

        assertThat(String.format("%016x", fingerprint)).isEqualTo(FINGERPRINT_AGREED_WITH_DISPATCH);
    }

    @Test
    void decisionIsDiscoverableAndRoundTripsAllOutcomesWithSingleObjectEncoding() throws Exception {
        AvroMessageCodec codec = AvroMessageCodec.forContracts();
        for (DispatchDecisionOutcome outcome : DispatchDecisionOutcome.values()) {
            DispatchDecision event = DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString())
                    .setOccurredAt(Instant.ofEpochMilli(1234)).setOrderId(UUID.randomUUID().toString())
                    .setCausationEventId(UUID.randomUUID().toString()).setOutcome(outcome).build();
            assertThat(codec.decode(codec.encode(event))).isEqualTo(event);
            assertThat(DispatchDecision.fromByteBuffer(event.toByteBuffer())).isEqualTo(event);
        }
    }

    @Test
    void anUnknownOutcomeIsTheDefaultSoAReaderFailsClosed() {
        Schema outcome = DispatchDecision.getClassSchema().getField("outcome").schema();
        DispatchDecision defaults = DispatchDecision.newBuilder().setEventId("event").setOccurredAt(Instant.EPOCH)
                .setOrderId("order").setCausationEventId("cause").build();

        assertThat(outcome.getEnumDefault()).isEqualTo(DispatchDecisionOutcome.UNKNOWN.name());
        assertThat(defaults.getOutcome()).isEqualTo(DispatchDecisionOutcome.UNKNOWN);
        assertThat(defaults.getMissionId()).isNull();
        assertThat(defaults.getRobotId()).isNull();
        assertThat(defaults.getReason()).isNull();
    }
}
