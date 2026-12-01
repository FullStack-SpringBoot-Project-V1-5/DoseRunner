package tn.rnu.eniso.doserunner.dispatch;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.datasource.hikari.pool-name=C017FleetPool", "dispatch.strategy=v2", "dispatch.grpc.port=0"})
@DirtiesContext
class LoadAwareFleetGrpcIT extends FleetGrpcIT {
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    tn.rnu.eniso.doserunner.dispatch.dao.MissionRepository workload;
    @Test void ownHoldCannotBypassOutstandingWorkGuard() {
        var own = request(); var first = reserve(own);
        String robot = first.getRobot().getRobotId();
        jdbc.update("INSERT INTO missions VALUES (?, ?, ?, 'ASSIGNED')", UUID.randomUUID(), UUID.randomUUID(), robot);
        assertThatThrownBy(() -> validated.process(event(own), "held-but-assigned"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("No eligible robot");
        assertThat(count("missions")).isOne();
        assertThat(count("dispatch_inbox")).isZero();
        assertThat(count("dispatch_outbox")).isZero();
        assertThat(jdbc.queryForObject("SELECT consumed FROM fleet_reservations", Boolean.class)).isFalse();
        assertThat(reserve(own)).isEqualTo(first);
    }
    @Test void etaAndReservationsUseRealOutstandingCountsWithoutStealingHolds() {
        jdbc.update("INSERT INTO missions VALUES (?, ?, 'R-01', 'ASSIGNED')", UUID.randomUUID(), UUID.randomUUID());
        var own = request();
        assertThat(eta(own).getRobot().getRobotId()).isEqualTo("R-02");
        var first = reserve(own);
        assertThat(first.getRobot().getRobotId()).isEqualTo("R-02");
        assertThat(eta(request()).getRobot().getRobotId()).isEqualTo("R-03");
        validated.process(event(own), "own-hold");
        assertThat(reserve(own)).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT robot_id FROM missions WHERE order_id=?", String.class,
                UUID.fromString(own.getOrder().getOrderId()))).isEqualTo("R-02");
    }
    @Test void workloadReadFailurePreservesExistingRepliesAndDuplicatePublications() {
        var own = request(); var first = reserve(own); var event = event(own);
        validated.process(event, "committed");
        byte[] bytes = jdbc.queryForObject("SELECT command FROM dispatch_outbox", byte[].class);
        org.mockito.Mockito.doThrow(new RuntimeException("synthetic workload outage")).when(workload).outstandingCounts();
        validated.process(event, "replay");
        validated.process(event(own), "new-event-same-mission");
        assertThat(jdbc.queryForObject("SELECT command FROM dispatch_outbox", byte[].class)).isEqualTo(bytes);
        assertThat(reserve(own)).isEqualTo(first);
        assertStatus(() -> eta(request()), io.grpc.Status.Code.INTERNAL);
        assertStatus(() -> reserve(request()), io.grpc.Status.Code.INTERNAL);
        assertThatThrownBy(() -> validated.process(event(request()), "new-work"))
                .hasMessage("synthetic workload outage");
        assertThat(count("missions")).isOne();
        assertThat(count("fleet_reservations")).isOne();
        assertThat(count("dispatch_outbox")).isOne();
        assertThat(count("dispatch_inbox")).isEqualTo(2);
        assertThat(count("dispatch_command_sequence")).isOne();
    }
}
