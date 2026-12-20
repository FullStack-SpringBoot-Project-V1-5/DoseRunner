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
    private static final RoutingProperties ROUTING = new RoutingProperties(Map.of(
            "CARDIO-2", new RoutingProperties.DeliveryPoint(12, 3)));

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
        RoutePlanner planner = new RoutingConfiguration().routePlanner("native", PROPERTIES, ROUTING);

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
        RoutePlanner planner = new RoutingConfiguration().routePlanner("native", PROPERTIES, ROUTING);

        assertThatThrownBy(() -> planner.plan(PHARMACY, new GridPoint(10, 0)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unknownPlannerFailsStartupInsteadOfFallingBack() {
        assertThatThrownBy(() -> new RoutingConfiguration().routePlanner("java", PROPERTIES, ROUTING))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void missingBlockedOrOutOfBoundsDeliveryPointsFailStartup() {
        for (var routing : java.util.List.of(new RoutingProperties(null), new RoutingProperties(Map.of()),
                new RoutingProperties(Map.of("wall", new RoutingProperties.DeliveryPoint(10, 0))),
                new RoutingProperties(Map.of("outside", new RoutingProperties.DeliveryPoint(40, 0))))) {
            assertThatThrownBy(() -> new RoutingConfiguration().routePlanner("native", PROPERTIES, routing))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void blockedPharmacyFailsStartup() {
        var properties = new DispatchMessagingProperties(10, 0, Map.of("R-01", "C1"));
        assertThatThrownBy(() -> new RoutingConfiguration().routePlanner("native", properties, ROUTING))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Pharmacy");
    }

    @Test
    void realNativeBoundaryZeroDistanceAndDisconnectedRoutes() throws Exception {
        var planner = new RoutingConfiguration().routePlanner("native", PROPERTIES, ROUTING);
        assertThat(planner.plan(PHARMACY, PHARMACY).path()).containsExactly(PHARMACY);
        assertThat(planner.plan(PHARMACY, PHARMACY).etaSeconds()).isZero();
        assertThat(planner.plan(PHARMACY, new GridPoint(39, 24)).path().getLast()).isEqualTo(new GridPoint(39, 24));
        String isolated = (".#" + ".".repeat(38) + "\n").repeat(25);
        var floor = tn.rnu.eniso.doserunner.dispatch.bo.HospitalFloor.load(new java.io.ByteArrayInputStream(
                isolated.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        var disconnected = new NativeRoutePlanner(floor, LibRoute.get()::route);
        assertThatThrownBy(() -> disconnected.plan(PHARMACY, new GridPoint(2, 0)))
                .isInstanceOf(IllegalStateException.class).hasMessage("No route to destination");
    }
}
