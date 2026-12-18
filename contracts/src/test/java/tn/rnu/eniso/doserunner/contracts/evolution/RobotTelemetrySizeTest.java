package tn.rnu.eniso.doserunner.contracts.evolution;

import org.apache.avro.io.Encoder;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumWriter;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class RobotTelemetrySizeTest {

    private static final RobotTelemetry SAMPLE = RobotTelemetry.newBuilder()
            .setRobotId("R-01").setX(12).setY(7).setBattery(85).build();

    @Test
    void oneTelemetryIsNineBytesInAvroAgainstFortyFourInJson() throws IOException {
        String json = json(SAMPLE);

        assertThat(json).isEqualTo("{\"robotId\":\"R-01\",\"x\":12,\"y\":7,\"battery\":85}");
        assertThat(json.getBytes(StandardCharsets.UTF_8)).hasSize(44);
        assertThat(binaryBody(SAMPLE)).hasSize(9);
        assertThat(RobotTelemetry.getEncoder().encode(SAMPLE).remaining()).isEqualTo(19);
    }

    @Test
    void theSavingGrowsWithTheFleetBecauseFieldNamesAreNeverSent() throws IOException {
        int robots = 20;
        int ticksPerMinute = 60;
        long jsonBytes = 0;
        long avroBytes = 0;
        for (int robot = 0; robot < robots; robot++) {
            RobotTelemetry tick = RobotTelemetry.newBuilder().setRobotId("R-%02d".formatted(robot + 1))
                    .setX(robot * 2).setY(robot).setBattery(100 - robot).build();
            jsonBytes += json(tick).getBytes(StandardCharsets.UTF_8).length;
            avroBytes += RobotTelemetry.getEncoder().encode(tick).remaining();
        }

        assertThat(jsonBytes * ticksPerMinute).isEqualTo(53_160);
        assertThat(avroBytes * ticksPerMinute).isEqualTo(22_800);
    }

    private static String json(RobotTelemetry telemetry) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Encoder encoder = EncoderFactory.get().jsonEncoder(RobotTelemetry.getClassSchema(), out);
        new SpecificDatumWriter<>(RobotTelemetry.class).write(telemetry, encoder);
        encoder.flush();
        return out.toString(StandardCharsets.UTF_8);
    }

    private static byte[] binaryBody(RobotTelemetry telemetry) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Encoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new SpecificDatumWriter<>(RobotTelemetry.class).write(telemetry, encoder);
        encoder.flush();
        return out.toByteArray();
    }
}
