package tn.rnu.eniso.doserunner.contracts.evolution;

import org.apache.avro.Schema;
import org.apache.avro.SchemaCompatibility;
import org.apache.avro.SchemaCompatibility.SchemaCompatibilityType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

final class SchemaCompatibilityGate {

    private static final String SHARED_TYPES_FOLDER = "common";

    static List<String> backwardIncompatibilities(Path baselineDir, Path currentDir) {
        Map<String, Schema> baseline = parseAll(baselineDir);
        Map<String, Schema> current = parseAll(currentDir);
        List<String> problems = new ArrayList<>();
        baseline.forEach((name, oldSchema) -> {
            Schema newSchema = current.get(name);
            if (newSchema == null) {
                problems.add(name + ": removed, consumers still reading it would break");
                return;
            }
            SchemaCompatibility.SchemaPairCompatibility result =
                    SchemaCompatibility.checkReaderWriterCompatibility(newSchema, oldSchema);
            if (result.getType() != SchemaCompatibilityType.COMPATIBLE) {
                result.getResult().getIncompatibilities().forEach(incompatibility -> problems.add(name + ": "
                        + incompatibility.getType() + " at " + incompatibility.getLocation() + " ("
                        + incompatibility.getMessage() + ")"));
            }
        });
        return problems;
    }

    static Map<String, Schema> parseAll(Path schemaDir) {
        Schema.Parser parser = new Schema.Parser();
        Map<String, Schema> schemas = new LinkedHashMap<>();
        for (Path file : schemaFilesSharedTypesFirst(schemaDir)) {
            try {
                Schema schema = parser.parse(file.toFile());
                schemas.put(schema.getFullName(), schema);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read " + file, e);
            }
        }
        return schemas;
    }

    private static List<Path> schemaFilesSharedTypesFirst(Path schemaDir) {
        try (Stream<Path> files = Files.walk(schemaDir)) {
            return files.filter(file -> file.toString().endsWith(".avsc"))
                    .sorted(Comparator.comparing((Path file) -> !isSharedType(schemaDir, file))
                            .thenComparing(Path::toString))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot list " + schemaDir, e);
        }
    }

    private static boolean isSharedType(Path schemaDir, Path file) {
        return schemaDir.relativize(file).getName(0).toString().equals(SHARED_TYPES_FOLDER);
    }

    private SchemaCompatibilityGate() {
    }
}
