package tn.rnu.eniso.doserunner.dispatch.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.dispatch.bo.HospitalFloor;
import tn.rnu.eniso.doserunner.dispatch.bo.ManhattanRoutePlanner;
import tn.rnu.eniso.doserunner.dispatch.bo.NativeRoutePlanner;
import tn.rnu.eniso.doserunner.dispatch.bo.RoutePlanner;
import tn.rnu.eniso.doserunner.nativelib.LibRoute;

@Configuration(proxyBeanMethods = false)
public class RoutingConfiguration {
    private static final Logger log = LoggerFactory.getLogger(RoutingConfiguration.class);

    @Bean
    RoutePlanner routePlanner(@Value("${dispatch.routing.planner:manhattan}") String planner,
                              DispatchMessagingProperties properties) {
        return switch (planner) {
            case "native" -> nativePlanner(properties);
            case "manhattan" -> {
                log.warn("Route planner: ManhattanRoutePlanner (pure Java, ignores obstacles); native A* is disabled");
                yield new ManhattanRoutePlanner();
            }
            default -> throw new IllegalArgumentException("Invalid dispatch.routing.planner '" + planner
                    + "': expected native or manhattan");
        };
    }

    @Bean
    InfoContributor routingInfo(@Value("${dispatch.routing.planner:manhattan}") String planner,
                                @Value("${dispatch.strategy:v1}") String version,
                                tn.rnu.eniso.doserunner.dispatch.bo.DispatchStrategy strategy) {
        return builder -> builder.withDetail("routing", java.util.Map.of("planner", planner))
            .withDetail("strategy", java.util.Map.of("version", version, "implementation", strategy.getClass().getName()));
    }

    private static RoutePlanner nativePlanner(DispatchMessagingProperties properties) {
        HospitalFloor floor = loadFloor();
        floor.validateReachable(new GridPoint(properties.pharmacyX(), properties.pharmacyY()), java.util.List.of());
        LibRoute libRoute = LibRoute.get();
        log.info("Route planner: native A* ({}) through FFM with a Java cell upcall, floor {}x{}", libRoute.library(),
                HospitalFloor.WIDTH, HospitalFloor.HEIGHT);
        return new NativeRoutePlanner(floor, (width, height, grid, sx, sy, gx, gy) ->
                libRoute.route(width, height, (x, y) -> grid[y * width + x] != 0, sx, sy, gx, gy));
    }

    private static HospitalFloor loadFloor() {
        try (InputStream input = RoutingConfiguration.class.getResourceAsStream("/routing/floor.txt")) {
            if (input == null) throw new IllegalStateException("routing/floor.txt missing from the classpath");
            return HospitalFloor.load(input);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
