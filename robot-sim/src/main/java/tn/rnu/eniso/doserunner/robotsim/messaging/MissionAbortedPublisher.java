package tn.rnu.eniso.doserunner.robotsim.messaging;

import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.robotsim.bo.SimulatedRobot.AbortedMission;

@Component
public class MissionAbortedPublisher {
    public record Publication(byte[] payload, String eventId, String orderId, String robotId,
            String traceId, String correlationId) {
        public Publication { payload = payload.clone(); }
        @Override public byte[] payload() { return payload.clone(); }
    }
    private final JmsTemplate template;
    private final AvroMessageCodec codec;

    public MissionAbortedPublisher(JmsTemplate template, AvroMessageCodec codec) {
        this.template = template; this.codec = codec;
    }
    public Publication prepare(AbortedMission abort) {
        var execution = abort.execution();
        var command = execution.command();
        var event = MissionAborted.newBuilder().setEventId(abort.eventId()).setOccurredAt(abort.occurredAt())
                .setOrderId(command.orderId()).setRobotId(command.robotId()).setMissionId(command.missionId())
                .setReason(AbortReason.LOW_BATTERY).setDetail(abort.detail()).build();
        return new Publication(codec.encode(event), abort.eventId(), command.orderId(), command.robotId(),
                execution.traceId(), execution.correlationId());
    }
    public void publish(Publication publication) {
        try {
            template.send(Addresses.EVENTS, session -> {
                var message = session.createBytesMessage();
                message.writeBytes(publication.payload());
                message.setStringProperty(MessageHeaders.EVENT_TYPE, "MissionAborted");
                message.setStringProperty(MessageHeaders.ORDER_ID, publication.orderId());
                message.setStringProperty(MessageHeaders.ROBOT_ID, publication.robotId());
                if (publication.traceId() != null) message.setStringProperty(MessageHeaders.TRACE_ID, publication.traceId());
                message.setJMSCorrelationID(publication.correlationId());
                message.setStringProperty("_AMQ_DUPL_ID", "robot-sim:mission-aborted:" + publication.eventId());
                return message;
            });
        } catch (org.springframework.jms.JmsException error) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof org.apache.activemq.artemis.api.core.ActiveMQDuplicateIdException) {
                    org.slf4j.LoggerFactory.getLogger(MissionAbortedPublisher.class)
                            .info("Broker confirmed previously published abort {}", publication.eventId());
                    return;
                }
            }
            throw error;
        }
    }
}
