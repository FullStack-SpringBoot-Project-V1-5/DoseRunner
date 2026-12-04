package tn.rnu.eniso.doserunner.robotsim;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.contracts.robot.MissionCommand;
import tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry;
import static org.assertj.core.api.Assertions.assertThat;

/** RobotLink uses generated APIs because the shared adapter's source/runtime requires Java 25. */
class RobotLinkEncodingTest {
    final AvroMessageCodec codec = AvroMessageCodec.forContracts();

    @Test void v2ReaderReadsBuilderV1BytesWithDefaults() throws Exception {
        var v2 = v2Schema();
        var telemetry = RobotTelemetry.newBuilder().setRobotId("R-01").setX(1).setY(2).setBattery(99).build();
        var encoded = telemetry.toByteBuffer();
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        var reader = new org.apache.avro.message.BinaryMessageDecoder<org.apache.avro.generic.GenericRecord>(
                org.apache.avro.generic.GenericData.get(), v2);
        reader.addSchema(RobotTelemetry.getClassSchema());
        var read = reader.decode(bytes);
        assertThat(read.get("robotId").toString()).isEqualTo("R-01");
        assertThat(read.get("x")).isEqualTo(1);
        assertThat(read.get("y")).isEqualTo(2);
        assertThat(read.get("battery")).isEqualTo(99);
        assertThat(read.get("status").toString()).isEqualTo("UNKNOWN");
        assertThat(read.get("temperatureC")).isNull();
        assertThat(bytes).isEqualTo(codec.encode(telemetry));
    }

    @Test void registeredV2WriterIsReadableByV1CodecAndGeneratedDecoder() throws Exception {
        var v2 = v2Schema();
        assertThat(org.apache.avro.SchemaCompatibility.checkReaderWriterCompatibility(
                v2, RobotTelemetry.getClassSchema()).getType())
                .isEqualTo(org.apache.avro.SchemaCompatibility.SchemaCompatibilityType.COMPATIBLE);
        assertThat(org.apache.avro.SchemaCompatibility.checkReaderWriterCompatibility(
                RobotTelemetry.getClassSchema(), v2).getType())
                .isEqualTo(org.apache.avro.SchemaCompatibility.SchemaCompatibilityType.COMPATIBLE);
        var record = new org.apache.avro.generic.GenericData.Record(v2);
        record.put("robotId", "R-02"); record.put("x", 3); record.put("y", 4); record.put("battery", 80);
        record.put("status", new org.apache.avro.generic.GenericData.EnumSymbol(v2.getField("status").schema(), "BUSY"));
        record.put("temperatureC", 30.5);
        var buffer = new org.apache.avro.message.BinaryMessageEncoder<org.apache.avro.generic.GenericRecord>(
                org.apache.avro.generic.GenericData.get(), v2).encode(record);
        byte[] bytes = new byte[buffer.remaining()]; buffer.get(bytes);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> codec.decode(bytes, RobotTelemetry.class))
                .isInstanceOf(tn.rnu.eniso.doserunner.contracts.AvroCodecException.class);
        codec.registerWriterSchema(v2);
        var expected = RobotTelemetry.newBuilder().setRobotId("R-02").setX(3).setY(4).setBattery(80).build();
        assertThat(codec.decode(bytes, RobotTelemetry.class)).isEqualTo(expected);
        var decoder = new org.apache.avro.message.BinaryMessageDecoder<RobotTelemetry>(
                new RobotTelemetry().getSpecificData(), RobotTelemetry.getClassSchema());
        decoder.addSchema(v2);
        assertThat(decoder.decode(bytes)).isEqualTo(expected);
    }

    private static org.apache.avro.Schema v2Schema() throws Exception {
        try (var input = RobotLinkEncodingTest.class.getResourceAsStream("/telemetry-v2.avsc")) {
            return new org.apache.avro.Schema.Parser().parse(input);
        }
    }

    @Test void generatedDecoderReadsDispatchCodecCommand() throws Exception {
        var command = new MissionCommand(UUID.randomUUID().toString(), "R-01", UUID.randomUUID().toString(), 1,
                List.of(new GridPoint(1,0)), "C1", Instant.ofEpochMilli(1234));
        assertThat(MissionCommand.fromByteBuffer(ByteBuffer.wrap(codec.encode(command)))).isEqualTo(command);
    }

    @Test void sharedCodecReadsGeneratedTelemetryEncoder() throws Exception {
        var telemetry = RobotTelemetry.newBuilder().setRobotId("R-01").setX(1).setY(0).setBattery(99).build();
        var encoded = telemetry.toByteBuffer();
        byte[] body = new byte[encoded.remaining()];
        encoded.get(body);
        assertThat(codec.decode(body, RobotTelemetry.class)).isEqualTo(telemetry);
        assertThat(body).isEqualTo(codec.encode(telemetry));
    }
}
