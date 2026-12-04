package tn.rnu.eniso.doserunner.contracts.evolution;

import org.apache.avro.Schema;
import org.apache.avro.SchemaCompatibility;
import org.apache.avro.SchemaCompatibility.SchemaCompatibilityType;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.message.BinaryMessageEncoder;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;

class RobotTelemetryEvolutionTest {

    private static final Schema V1 = load("RobotTelemetry-v1.avsc");
    private static final Schema V2 = load("RobotTelemetry-v2.avsc");
    private static final Schema V3_BREAKING = load("RobotTelemetry-v3-breaking.avsc");

    @Test
    void theV1TestSchemaIsTheFrozenProductionSchema() {
        assertThat(AvroMessageCodec.fingerprint(V1)).isEqualTo(AvroMessageCodec.fingerprint(RobotTelemetry.getClassSchema()));
    }

    @Test
    void aV2ReaderReadsAV1RobotAndFillsTheDefaults() throws IOException {
        GenericRecord fromV1Robot = v1Telemetry("R-01", 3, 4, 87);

        GenericRecord read = readAs(write(fromV1Robot, V1), V1, V2);

        assertThat(read.get("robotId").toString()).isEqualTo("R-01");
        assertThat(read.get("battery")).isEqualTo(87);
        assertThat(read.get("status").toString()).isEqualTo("UNKNOWN");
        assertThat(read.get("temperatureC")).isNull();
    }

    @Test
    void aV1ReaderReadsAV2RobotAndIgnoresTheNewFields() throws IOException {
        GenericRecord fromV2Robot = v2Telemetry("R-02", 5, 6, 64, "BUSY", 41.5);

        GenericRecord read = readAs(write(fromV2Robot, V2), V2, V1);

        assertThat(read.getSchema().getFields()).hasSize(4);
        assertThat(read.get("robotId").toString()).isEqualTo("R-02");
        assertThat(read.get("x")).isEqualTo(5);
        assertThat(read.get("battery")).isEqualTo(64);
    }

    @Test
    void v1AndV2AreCompatibleInBothDirections() {
        assertThat(compatibility(V2, V1)).isEqualTo(SchemaCompatibilityType.COMPATIBLE);
        assertThat(compatibility(V1, V2)).isEqualTo(SchemaCompatibilityType.COMPATIBLE);
    }

    @Test
    void aV3AddingAFieldWithoutDefaultIsRejected() {
        SchemaCompatibility.SchemaPairCompatibility result =
                SchemaCompatibility.checkReaderWriterCompatibility(V3_BREAKING, V2);

        assertThat(result.getType()).isEqualTo(SchemaCompatibilityType.INCOMPATIBLE);
        assertThat(result.getResult().getIncompatibilities())
                .anySatisfy(incompatibility -> assertThat(incompatibility.getMessage()).contains("firmwareVersion"));
    }

    @Test
    void oneConsumerReadsV1AndV2RobotsOnTheSameAddressWithoutRedeploying() {
        AvroMessageCodec consumerCodec = AvroMessageCodec.forContracts();
        consumerCodec.registerWriterSchema(V2);
        byte[] fromV1Robot = AvroMessageCodec.forContracts().encode(RobotTelemetry.newBuilder().setRobotId("R-01")
                .setX(1).setY(2).setBattery(90).build());
        byte[] fromV2Robot = singleObject(v2Telemetry("R-02", 7, 8, 55, "CHARGING", 30.0), V2);

        RobotTelemetry first = consumerCodec.decode(fromV1Robot, RobotTelemetry.class);
        RobotTelemetry second = consumerCodec.decode(fromV2Robot, RobotTelemetry.class);

        assertThat(first.getRobotId()).isEqualTo("R-01");
        assertThat(second.getRobotId()).isEqualTo("R-02");
        assertThat(second.getBattery()).isEqualTo(55);
        assertThat(AvroMessageCodec.fingerprint(fromV1Robot)).isNotEqualTo(AvroMessageCodec.fingerprint(fromV2Robot));
    }

    private static SchemaCompatibilityType compatibility(Schema reader, Schema writer) {
        return SchemaCompatibility.checkReaderWriterCompatibility(reader, writer).getType();
    }

    private static GenericRecord v1Telemetry(String robotId, int x, int y, int battery) {
        GenericRecord telemetry = new GenericData.Record(V1);
        telemetry.put("robotId", robotId);
        telemetry.put("x", x);
        telemetry.put("y", y);
        telemetry.put("battery", battery);
        return telemetry;
    }

    private static GenericRecord v2Telemetry(String robotId, int x, int y, int battery, String status,
                                             Double temperatureC) {
        GenericRecord telemetry = new GenericData.Record(V2);
        telemetry.put("robotId", robotId);
        telemetry.put("x", x);
        telemetry.put("y", y);
        telemetry.put("battery", battery);
        telemetry.put("status", new GenericData.EnumSymbol(V2.getField("status").schema(), status));
        telemetry.put("temperatureC", temperatureC);
        return telemetry;
    }

    private static byte[] write(GenericRecord record, Schema writer) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new GenericDatumWriter<GenericRecord>(writer).write(record, encoder);
        encoder.flush();
        return out.toByteArray();
    }

    private static GenericRecord readAs(byte[] bytes, Schema writer, Schema reader) throws IOException {
        return new GenericDatumReader<GenericRecord>(writer, reader)
                .read(null, DecoderFactory.get().binaryDecoder(bytes, null));
    }

    private static byte[] singleObject(GenericRecord record, Schema writer) {
        try {
            ByteBuffer buffer = new BinaryMessageEncoder<GenericRecord>(GenericData.get(), writer).encode(record);
            byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            return bytes;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Schema load(String name) {
        try (InputStream in = RobotTelemetryEvolutionTest.class.getResourceAsStream("/evolution/" + name)) {
            return new Schema.Parser().parse(in);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read test schema " + name, e);
        }
    }
}
