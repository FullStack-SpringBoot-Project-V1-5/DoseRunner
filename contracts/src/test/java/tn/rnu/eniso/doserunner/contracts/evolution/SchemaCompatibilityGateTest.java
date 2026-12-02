package tn.rnu.eniso.doserunner.contracts.evolution;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaCompatibilityGateTest {

    static final String BASELINE_PROPERTY = "avro.baseline.dir";

    private static final Path CURRENT_SCHEMAS = Path.of("src", "main", "avro");
    private static final Path TELEMETRY = Path.of("robot", "RobotTelemetry.avsc");

    @Test
    void allContractSchemasParseTogether() {
        assertThat(SchemaCompatibilityGate.parseAll(CURRENT_SCHEMAS))
                .containsKeys("tn.rnu.eniso.doserunner.contracts.events.OrderValidated",
                        "tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry",
                        "tn.rnu.eniso.doserunner.contracts.grpc.EtaReply");
    }

    @Test
    void unchangedSchemasPass() {
        assertThat(SchemaCompatibilityGate.backwardIncompatibilities(CURRENT_SCHEMAS, CURRENT_SCHEMAS)).isEmpty();
    }

    @Test
    void addingFieldsWithDefaultsPasses(@TempDir Path proposed) throws IOException {
        copyContracts(proposed);
        replaceWithTestSchema(proposed, "RobotTelemetry-v2.avsc");

        assertThat(SchemaCompatibilityGate.backwardIncompatibilities(CURRENT_SCHEMAS, proposed)).isEmpty();
    }

    @Test
    void addingAFieldWithoutDefaultFails(@TempDir Path baseline, @TempDir Path proposed) throws IOException {
        copyContracts(baseline);
        replaceWithTestSchema(baseline, "RobotTelemetry-v2.avsc");
        copyContracts(proposed);
        replaceWithTestSchema(proposed, "RobotTelemetry-v3-breaking.avsc");

        assertThat(SchemaCompatibilityGate.backwardIncompatibilities(baseline, proposed))
                .singleElement().asString()
                .contains("RobotTelemetry", "READER_FIELD_MISSING_DEFAULT_VALUE", "firmwareVersion");
    }

    @Test
    void removingASchemaFails(@TempDir Path proposed) throws IOException {
        copyContracts(proposed);
        Files.delete(proposed.resolve("events").resolve("MissionAborted.avsc"));

        assertThat(SchemaCompatibilityGate.backwardIncompatibilities(CURRENT_SCHEMAS, proposed))
                .singleElement().asString().contains("MissionAborted", "removed");
    }

    @Test
    @EnabledIfSystemProperty(named = BASELINE_PROPERTY, matches = ".+")
    void thisBranchIsBackwardCompatibleWithTheBaseBranch() {
        Path baseline = Path.of(System.getProperty(BASELINE_PROPERTY));

        assertThat(SchemaCompatibilityGate.backwardIncompatibilities(baseline, CURRENT_SCHEMAS))
                .as("schemas changed in a way that breaks existing readers or writers")
                .isEmpty();
    }

    private static void copyContracts(Path target) throws IOException {
        try (Stream<Path> files = Files.walk(CURRENT_SCHEMAS)) {
            for (Path source : files.filter(file -> file.toString().endsWith(".avsc")).toList()) {
                Path copy = target.resolve(CURRENT_SCHEMAS.relativize(source).toString());
                Files.createDirectories(copy.getParent());
                Files.copy(source, copy);
            }
        }
    }

    private static void replaceWithTestSchema(Path schemaDir, String testSchema) throws IOException {
        try (InputStream in = SchemaCompatibilityGateTest.class.getResourceAsStream("/evolution/" + testSchema)) {
            Files.copy(in, schemaDir.resolve(TELEMETRY), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
