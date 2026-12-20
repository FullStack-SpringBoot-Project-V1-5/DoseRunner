package tn.rnu.eniso.doserunner.custody.facade;

import org.apache.avro.specific.SpecificRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.contracts.events.DeliveryConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.OrderPlaced;
import tn.rnu.eniso.doserunner.contracts.events.OrderValidated;
import tn.rnu.eniso.doserunner.contracts.events.PickupConfirmed;
import tn.rnu.eniso.doserunner.custody.bo.LinkType;

import java.util.Optional;

@Service
public class CustodyEventFacade {

    public static final String DISPATCH_ACTOR = "dispatch-service";

    private static final Logger log = LoggerFactory.getLogger(CustodyEventFacade.class);

    private final CustodyFacade custody;

    public CustodyEventFacade(CustodyFacade custody) {
        this.custody = custody;
    }

    @Transactional
    public Optional<CustodyLinkView> onEvent(SpecificRecord event, byte[] payload) {
        Optional<RecordCommand> command = toCommand(event, payload);
        if (command.isEmpty()) {
            log.debug("{} does not create a custody link", event.getSchema().getName());
            return Optional.empty();
        }
        return Optional.of(custody.record(command.get()));
    }

    static Optional<RecordCommand> toCommand(SpecificRecord event, byte[] payload) {
        return switch (event) {
            case OrderPlaced e -> Optional.of(new RecordCommand(e.getEventId(), e.getOrderId(), LinkType.ORDER_PLACED,
                    e.getNurseId(), null, payload, e.getOccurredAt()));
            case OrderValidated e -> Optional.of(new RecordCommand(e.getEventId(), e.getOrderId(),
                    LinkType.ORDER_VALIDATED, e.getPharmacistId(), null, payload, e.getOccurredAt()));
            case DispatchDecision e when e.getOutcome() == DispatchDecisionOutcome.ACCEPTED ->
                    Optional.of(new RecordCommand(e.getEventId(), e.getOrderId(), LinkType.ROBOT_ASSIGNED,
                            DISPATCH_ACTOR, e.getRobotId(), payload, e.getOccurredAt()));
            case PickupConfirmed e -> Optional.of(new RecordCommand(e.getEventId(), e.getOrderId(),
                    LinkType.PICKUP_CONFIRMED, e.getPharmacistId(), e.getRobotId(), payload, e.getOccurredAt()));
            case DeliveryConfirmed e -> Optional.of(new RecordCommand(e.getEventId(), e.getOrderId(),
                    LinkType.DELIVERY_CONFIRMED, e.getNurseId(), e.getRobotId(), payload, e.getOccurredAt()));
            case MissionAborted e -> Optional.of(new RecordCommand(e.getEventId(), e.getOrderId(),
                    LinkType.MISSION_ABORTED, DISPATCH_ACTOR, e.getRobotId(), payload, e.getOccurredAt()));
            default -> Optional.empty();
        };
    }
}
