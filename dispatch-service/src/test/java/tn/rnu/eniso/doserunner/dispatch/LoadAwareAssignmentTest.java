package tn.rnu.eniso.doserunner.dispatch;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.datasource.hikari.pool-name=C017AssignmentPool", "dispatch.strategy=v2", "dispatch.grpc.port=0"})
@DirtiesContext
class LoadAwareAssignmentTest extends DispatchAssignmentTest {
    @Test void realCountsIncludeZerosAndOnlyAssignedMissionsAndGuardInconsistentIdle() {
        jdbc.update("INSERT INTO missions VALUES (?, ?, 'R-01', 'ASSIGNED')", UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO missions VALUES (?, ?, 'R-01', 'ASSIGNED')", UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO missions VALUES (?, ?, 'R-02', 'COMPLETED')", UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO missions VALUES (?, ?, 'R-03', 'ABORTED')", UUID.randomUUID(), UUID.randomUUID());
        assertThat(missions.outstandingCounts()).extracting(c -> java.util.Map.entry(c.getRobotId(), c.getAssignedCount()))
                .containsExactlyInAnyOrder(entry("R-01", 2L), entry("R-02", 0L), entry("R-03", 0L));
        assertThat(facade.assignMission(UUID.randomUUID(), 0, 0).orElseThrow().getRobot().getId()).isEqualTo("R-02");
        assertThat(robots.findById("R-01").orElseThrow().getStatus().name()).isEqualTo("IDLE");
    }
}
