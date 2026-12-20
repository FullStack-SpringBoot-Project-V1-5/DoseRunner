package tn.rnu.eniso.doserunner.dispatch.bo;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import static org.assertj.core.api.Assertions.*;

class HospitalFloorTest {
    static String openGrid() { return (".".repeat(40) + "\n").repeat(25); }
    static HospitalFloor load(String text) throws IOException {
        return HospitalFloor.load(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void acceptsLineEndingsWithOrWithoutFinalNewline(String newline) throws Exception {
        String text = (".".repeat(40) + newline).repeat(25);
        for (String version : List.of(text, text.substring(0, text.length() - newline.length()))) {
            var floor = load(version);
            assertThat(floor.occupancy()).hasSize(1000).containsOnly((byte) 0);
            assertThat(floor.isFree(39, 24)).isTrue();
            assertThat(floor.isFree(40, 24)).isFalse();
            assertThat(floor.isFree(39, 25)).isFalse();
            assertThat(floor.isFree(-1, 0)).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 24, 26, 100})
    void rejectsWrongRowCount(int rows) {
        assertThatThrownBy(() -> load((".".repeat(40) + "\n").repeat(rows)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ".", ".........................................", "\t......................................."})
    void rejectsWrongRowWidth(String row) {
        assertThatThrownBy(() -> load(row + "\n" + (".".repeat(40) + "\n").repeat(24)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "0", "P", "é", "\uFEFF", "\u0000", "\r"})
    void rejectsAnythingExceptAsciiDotAndHash(String invalid) {
        assertThatThrownBy(() -> load(invalid + openGrid().substring(1)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void rejectsExtraBlankRowsAndPropagatesIoErrors() {
        assertThatThrownBy(() -> load(openGrid() + "\n")).isInstanceOf(IllegalArgumentException.class);
        var broken = new java.io.InputStream() {
            @Override public int read() throws IOException { throw new IOException("synthetic read failure"); }
        };
        assertThatThrownBy(() -> HospitalFloor.load(broken)).isInstanceOf(IOException.class);
    }

    @Test void occupancyIsRowMajorAndDefensivelyCopied() throws Exception {
        var text = new StringBuilder(openGrid()); text.setCharAt(2 * 41 + 3, '#');
        var floor = load(text.toString());
        byte[] bytes = floor.occupancy();
        assertThat(bytes[2 * 40 + 3]).isEqualTo((byte) 1);
        bytes[2 * 40 + 3] = 0;
        assertThat(floor.isFree(3, 2)).isFalse();
        assertThat(floor.isFree(2, 3)).isTrue();
    }

    @Test void rejectsBlockedOutOfBoundsAndUnreachableEndpoints() throws Exception {
        var floor = load((".#" + ".".repeat(38) + "\n").repeat(25));
        var pharmacy = new GridPoint(0, 0);
        for (var point : List.of(new GridPoint(1, 0), new GridPoint(2, 0), new GridPoint(40, 0))) {
            assertThatThrownBy(() -> floor.validateReachable(pharmacy, List.of(point)))
                .isInstanceOf(IllegalArgumentException.class);
        }
        for (var point : List.of(new GridPoint(1, 0), new GridPoint(-1, 0))) {
            assertThatThrownBy(() -> floor.validateReachable(point, List.of(pharmacy)))
                .isInstanceOf(IllegalArgumentException.class);
        }
        floor.validateReachable(pharmacy, List.of(pharmacy, new GridPoint(0, 24)));
    }

    @Test void bundledFixtureConnectsPharmacyToEveryActualSeededWard() throws Exception {
        try (var input = getClass().getResourceAsStream("/routing/floor.txt")) {
            assertThat(input).isNotNull();
            var floor = HospitalFloor.load(input);
            String seeds = Files.readString(Path.of("../order-service/src/main/resources/db/migration/V2__seed_formulary.sql"));
            var matcher = Pattern.compile("\\('([A-Z0-9-]+)',\\s*'[^']*',\\s*(\\d+),\\s*(\\d+),\\s*(TRUE|FALSE)\\)").matcher(seeds);
            var wards = new ArrayList<GridPoint>();
            GridPoint pharmacy = null;
            while (matcher.find()) {
                var point = new GridPoint(Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)));
                if (matcher.group(1).equals("PHARMACY")) pharmacy = point;
                else if (matcher.group(4).equals("TRUE")) wards.add(point);
            }
            assertThat(pharmacy).isEqualTo(new GridPoint(0, 0));
            assertThat(wards).hasSize(7);
            floor.validateReachable(pharmacy, wards);
            assertThat(floor.occupancy()).contains((byte) 1);
        }
    }
}
