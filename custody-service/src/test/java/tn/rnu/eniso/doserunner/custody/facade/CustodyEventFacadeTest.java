package tn.rnu.eniso.doserunner.custody.facade;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.custody.bo.LinkType;
import static org.assertj.core.api.Assertions.assertThat;

class CustodyEventFacadeTest {
    private static final byte[] PAYLOAD = {1, 2, 3};

    static DispatchDecision decision(DispatchDecisionOutcome outcome) {
        return DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(Instant.now())
            .setOrderId(UUID.randomUUID().toString()).setCausationEventId(UUID.randomUUID().toString())
            .setOutcome(outcome).setMissionId(UUID.randomUUID().toString()).setRobotId("R-02")
            .setReason(outcome == DispatchDecisionOutcome.ACCEPTED ? null : "DISPATCH_TIMEOUT").build();
    }

    @Test
    void onlyAnAcceptedDecisionSignsTheRobotAssignment() {
        var accepted = decision(DispatchDecisionOutcome.ACCEPTED);
        var command = CustodyEventFacade.toCommand(accepted, PAYLOAD).orElseThrow();
        assertThat(command.type()).isEqualTo(LinkType.ROBOT_ASSIGNED);
        assertThat(command.robotId()).isEqualTo("R-02");
        assertThat(command.eventId()).isEqualTo(accepted.getEventId());
        assertThat(command.payload()).isEqualTo(PAYLOAD);
    }

    @ParameterizedTest
    @EnumSource(value = DispatchDecisionOutcome.class, names = "ACCEPTED", mode = EnumSource.Mode.EXCLUDE)
    void aRefusedDecisionLeavesNoCustodyLink(DispatchDecisionOutcome outcome) {
        assertThat(CustodyEventFacade.toCommand(decision(outcome), PAYLOAD)).isEmpty();
    }
}
