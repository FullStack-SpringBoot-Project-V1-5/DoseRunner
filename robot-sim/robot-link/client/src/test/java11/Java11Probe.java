import tn.rnu.eniso.doserunner.robotlink.*;
import tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;

public final class Java11Probe {
    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 11) throw new AssertionError("Not running Java 11");
        verifyTelemetryEvolution();
        try (ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory(args[0]);
             RobotLink link = new JmsRobotLink(factory, "JAVA11", "c007", "c007-test")) {
            if (args[0].contains("ha=true")) {
                if (!factory.isHA() || factory.getReconnectAttempts() != -1 || factory.getInitialConnectAttempts() != 0)
                    throw new AssertionError("HA configuration not applied");
                System.out.println("JAVA11_HA_SETTINGS_OK client=" + factory.getClass().getProtectionDomain().getCodeSource().getLocation());
            }
            CommandDelivery first = link.receive(15000).orElseThrow();
            if (first.deliveryCount() != 1) throw new AssertionError("Initial delivery count");
            link.rollback(first);
            CommandDelivery retry = link.receive(15000).orElseThrow();
            if (retry.deliveryCount() != 2 || !first.command().equals(retry.command())) throw new AssertionError("Redelivery");
            link.publishTelemetry(RobotTelemetry.newBuilder().setRobotId("JAVA11").setX(1).setY(0).setBattery(99).build(), retry);
            link.acknowledge(retry);
            if (link.receive(200).isPresent()) throw new AssertionError("Unexpected delivery after commit");
        }
        System.out.println("JAVA11_LINK_OK " + System.getProperty("java.version"));
    }
    private static void verifyTelemetryEvolution() throws Exception {
        tn.rnu.eniso.doserunner.contracts.AvroTrust.install();
        org.apache.avro.Schema v2;
        try (var input = Java11Probe.class.getResourceAsStream("/telemetry-v2.avsc")) {
            v2 = new org.apache.avro.Schema.Parser().parse(input);
        }
        var v1 = RobotTelemetry.newBuilder().setRobotId("JAVA11").setX(1).setY(2).setBattery(99).build();
        var reader = new org.apache.avro.message.BinaryMessageDecoder<org.apache.avro.generic.GenericRecord>(
                org.apache.avro.generic.GenericData.get(), v2);
        reader.addSchema(RobotTelemetry.getClassSchema());
        var evolved = reader.decode(v1.toByteBuffer());
        if (!"UNKNOWN".equals(evolved.get("status").toString()) || evolved.get("temperatureC") != null)
            throw new AssertionError("v2 defaults");
        evolved.put("status", new org.apache.avro.generic.GenericData.EnumSymbol(v2.getField("status").schema(), "BUSY"));
        evolved.put("temperatureC", 30.5);
        var writer = new org.apache.avro.message.BinaryMessageEncoder<org.apache.avro.generic.GenericRecord>(
                org.apache.avro.generic.GenericData.get(), v2);
        var decoder = new org.apache.avro.message.BinaryMessageDecoder<RobotTelemetry>(
                v1.getSpecificData(), RobotTelemetry.getClassSchema());
        decoder.addSchema(v2);
        if (!v1.equals(decoder.decode(writer.encode(evolved)))) throw new AssertionError("v1 reads v2");
        System.out.println("JAVA11_TELEMETRY_V1_V2_OK");
    }

}
