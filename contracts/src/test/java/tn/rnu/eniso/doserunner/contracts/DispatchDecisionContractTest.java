package tn.rnu.eniso.doserunner.contracts;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import static org.assertj.core.api.Assertions.assertThat;

class DispatchDecisionContractTest {
    @Test void decisionIsDiscoverableAndRoundTripsAllOutcomesWithSingleObjectEncoding() throws Exception {
        var codec = AvroMessageCodec.forContracts();
        for (var outcome : DispatchDecisionOutcome.values()) {
            var event = DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString())
                .setOccurredAt(Instant.ofEpochMilli(1234)).setOrderId(UUID.randomUUID().toString())
                .setCausationEventId(UUID.randomUUID().toString()).setOutcome(outcome).build();
            assertThat(codec.decode(codec.encode(event))).isEqualTo(event);
            assertThat(DispatchDecision.fromByteBuffer(event.toByteBuffer())).isEqualTo(event);
        }
        var defaults = DispatchDecision.newBuilder().setEventId("event").setOccurredAt(Instant.EPOCH)
            .setOrderId("order").setCausationEventId("cause").build();
        assertThat(defaults.getOutcome()).isEqualTo(DispatchDecisionOutcome.UNKNOWN);
        assertThat(defaults.getMissionId()).isNull();
        assertThat(defaults.getRobotId()).isNull();
        assertThat(defaults.getReason()).isNull();
    }
}
