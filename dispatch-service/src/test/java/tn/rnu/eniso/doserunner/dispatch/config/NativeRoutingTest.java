package tn.rnu.eniso.doserunner.dispatch.config;

import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.dispatch.bo.ManhattanRoutePlanner;
import tn.rnu.eniso.doserunner.dispatch.bo.NativeRoutePlanner;
import tn.rnu.eniso.doserunner.dispatch.bo.RoutePlanner;
import tn.rnu.eniso.doserunner.nativelib.LibRoute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class NativeRoutingTest {
    private static final GridPoint PHARMACY = new GridPoint(0, 0);
    private static final GridPoint CARDIO_2 = new GridPoint(12, 3);
    private static final DispatchMessagingProperties PROPERTIES =
            new DispatchMessagingProperties(0, 0, Map.of("R-01", "C1"));

    @BeforeAll
    static void requireLibroute() {
        try {
            LibRoute.get();
        } catch (IllegalStateException missing) {
            if ("true".equals(System.getenv("DOSERUNNER_NATIVE_REQUIRED"))) throw missing;
            assumeTrue(false, "libroute not on the library path");
        }
    }

    @Test
    void nativePlannerRoutesAroundTheWallThroughTheDoorway() {
        RoutePlanner planner = new RoutingConfiguration().routePlanner("native", PROPERTIES);

        var route = planner.plan(PHARMACY, CARDIO_2);

        assertThat(planner).isInstanceOf(NativeRoutePlanner.class);
        assertThat(route.path().getFirst()).isEqualTo(PHARMACY);
        assertThat(route.path().getLast()).isEqualTo(CARDIO_2);
        assertThat(route.path()).contains(new GridPoint(10, 7));
        assertThat(route.etaSeconds()).isEqualTo(route.path().size() - 1)
                .isGreaterThan(new ManhattanRoutePlanner().plan(PHARMACY, CARDIO_2).etaSeconds());
    }

    @Test
    void nativePlannerRejectsDestinationsOnWalls() {
        RoutePlanner planner = new RoutingConfiguration().routePlanner("native", PROPERTIES);

        assertThatThrownBy(() -> planner.plan(PHARMACY, new GridPoint(10, 0)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unknownPlannerFailsStartupInsteadOfFallingBack() {
        assertThatThrownBy(() -> new RoutingConfiguration().routePlanner("java", PROPERTIES))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
