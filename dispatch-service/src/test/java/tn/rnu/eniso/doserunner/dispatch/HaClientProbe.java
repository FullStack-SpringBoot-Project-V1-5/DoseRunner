package tn.rnu.eniso.doserunner.dispatch;

import jakarta.jms.*;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry;
import tn.rnu.eniso.doserunner.dispatch.messaging.DlqManagementReader;

/** Executed inside the HA network with the packaged application's actual runtime libraries. */
public final class HaClientProbe {
    public static void main(String[] args) throws Exception {
        var dlq = new DlqManagementReader(
                "(tcp://artemis:61616,tcp://artemis-backup:61616)?ha=true&reconnectAttempts=-1&initialConnectAttempts=0&callTimeout=2000",
                "c018", "c018-test");
        try {
            if (dlq.messageCount() != 0) throw new AssertionError("Expected empty isolated DLQ");
            System.out.println("C022_HA_DLQ_OK");
        } finally { dlq.close(); }
        try (var factory = new ActiveMQConnectionFactory(
                "(tcp://artemis:61616,tcp://artemis-backup:61616)?ha=true&reconnectAttempts=-1&initialConnectAttempts=0&callTimeout=2000")) {
            if (!factory.isHA() || factory.getReconnectAttempts() != -1 || factory.getInitialConnectAttempts() != 0)
                throw new AssertionError("HA settings not applied");
            String source = factory.getClass().getProtectionDomain().getCodeSource().getLocation().toString();
            if (!source.contains("artemis-jakarta-client-2.53.0.jar")) throw new AssertionError(source);
            try (var connection = factory.createConnection("c018", "c018-test");
                 var session = connection.createSession(true, Session.SESSION_TRANSACTED);
                 var producer = session.createProducer(session.createTopic(Addresses.ROBOT_TELEMETRY));
                 var consumer = session.createConsumer(session.createQueue("robot.telemetry::dispatch-service.telemetry"))) {
                connection.start();
                var codec = AvroMessageCodec.forContracts();
                var record = RobotTelemetry.newBuilder().setRobotId("C018-CLIENT").setX(1).setY(0).setBattery(99).build();
                producer.send(new AvroJmsMessages(codec).toMessage(session, record), DeliveryMode.PERSISTENT, 4, 0);
                session.commit();
                var raw = (BytesMessage) consumer.receive(5000);
                if (raw == null || raw.getJMSDeliveryMode() != DeliveryMode.PERSISTENT) throw new AssertionError("Missing persistent Avro");
                byte[] body = new byte[(int) raw.getBodyLength()];
                if (raw.readBytes(body) != body.length || !codec.decode(body, RobotTelemetry.class).equals(record))
                    throw new AssertionError("Avro round trip");
                session.commit();
                System.out.println("C018_NETWORK_CLIENT_OK " + source + " Java=" + Runtime.version());
            }
        }
    }
}
