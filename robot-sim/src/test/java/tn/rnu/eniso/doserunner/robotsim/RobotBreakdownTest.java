package tn.rnu.eniso.doserunner.robotsim;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.robotsim.bo.*;
import tn.rnu.eniso.doserunner.robotsim.facade.SimulationFleet;
import tn.rnu.eniso.doserunner.robotsim.messaging.TelemetryPublisher;
import tn.rnu.eniso.doserunner.robotsim.messaging.MissionAbortedPublisher;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RobotBreakdownTest {
    final AtomicLong time = new AtomicLong();
    final TelemetryPublisher publisher = mock(TelemetryPublisher.class);
    final SimulationFleet fleet = new SimulationFleet(publisher, mock(MissionAbortedPublisher.class), time::get, 0, 0, false);
    @AfterEach void close() { fleet.close(); }
    static GridPoint[] route(int length) {
        var cells = new GridPoint[length];
        for (int i = 0; i < length; i++) cells[i] = new GridPoint(i + 1, 0);
        return cells;
    }
    void tick(int second) { time.set(TimeUnit.SECONDS.toNanos(second)); fleet.tick("R-01"); }

    @ParameterizedTest @ValueSource(ints = {96, 97})
    void strictBoundaryAbortsActiveAndWaitingBeforeFinalCompletionOrPromotion(int length) {
        var active = SimulationFleetTest.command("R-01", 1, route(length));
        var waiting = SimulationFleetTest.command("R-01", 2, new GridPoint(0, 1));
        fleet.accept(active, "active-trace", "active-correlation");
        fleet.accept(waiting, "waiting-trace", "waiting-correlation");
        for (int i = 1; i <= 95; i++) tick(i);
        assertThat(fleet.snapshot("R-01").battery()).isEqualTo(5);
        assertThat(fleet.snapshot("R-01").disabled()).isFalse();
        assertThat(fleet.snapshot("R-01").activeMission()).isEqualTo(active.getMissionId());
        assertThat(fleet.snapshot("R-01").waiting()).isTrue();
        var before = Instant.now();
        tick(96);
        var snapshot = fleet.snapshot("R-01");
        assertThat(snapshot.battery()).isEqualTo(4);
        assertThat(snapshot.x()).isEqualTo(96);
        assertThat(snapshot.y()).isZero();
        assertThat(snapshot.disabled()).isTrue();
        assertThat(snapshot.activeMission()).isNull();
        assertThat(snapshot.waiting()).isFalse();
        assertThat(snapshot.lastAcceptedSeq()).isEqualTo(2);
        var aborts = snapshot.abortedMissions();
        assertThat(aborts).hasSize(2);
        assertThat(aborts).extracting(a -> a.execution().command().missionId())
                .containsExactly(active.getMissionId(), waiting.getMissionId());
        assertThat(aborts).extracting(a -> a.execution().command().orderId())
                .containsExactly(active.getOrderId(), waiting.getOrderId());
        assertThat(aborts).extracting(a -> a.execution().traceId()).containsExactly("active-trace", "waiting-trace");
        assertThat(aborts).extracting(a -> a.execution().correlationId()).containsExactly("active-correlation", "waiting-correlation");
        assertThat(aborts.get(0).detail()).contains("active mission stopped");
        assertThat(aborts.get(1).detail()).contains("waiting mission never started");
        assertThat(aborts).extracting(a -> UUID.fromString(a.eventId())).doesNotHaveDuplicates();
        assertThat(aborts.get(0).occurredAt()).isBetween(before, Instant.now());
        assertThat(aborts.get(1).occurredAt()).isEqualTo(aborts.get(0).occurredAt());
        assertThatThrownBy(() -> aborts.clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(fleet.accept(active, "replay-trace", null)).isFalse();
        assertThat(fleet.accept(waiting, null, null)).isFalse();
        active.setSeq(3);
        assertThatThrownBy(() -> fleet.accept(active, null, null)).hasMessageContaining("Conflicting");
        var unknown = SimulationFleetTest.command("R-01", 3, new GridPoint(1, 0));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> fleet.accept(unknown, null, null)).hasMessageContaining("disabled");
            tick(100 + i);
            assertThat(fleet.snapshot("R-01")).isEqualTo(snapshot);
        }
        verify(publisher, times(96)).publish(any(), any());
        reset(publisher);
        fleet.accept(SimulationFleetTest.command("R-02", 1, new GridPoint(0, 1)), null, null);
        time.addAndGet(TimeUnit.SECONDS.toNanos(1)); fleet.tick("R-02");
        assertThat(fleet.snapshot("R-02").y()).isEqualTo(1);
        assertThat(fleet.snapshot("R-02").disabled()).isFalse();
        verify(publisher).publish(any(), any());
        fleet.close();
        assertThat(fleet.snapshot("R-01")).isEqualTo(snapshot);
        assertThatThrownBy(() -> fleet.accept(waiting, null, null)).hasMessageContaining("stopped");
    }

    @Test void failedAndSlowLastTelemetryPausesBeforeBreakdownWithoutCatchUp() {
        fleet.accept(SimulationFleetTest.command("R-01", 1, route(97)), null, null);
        for (int i = 1; i <= 95; i++) tick(i);
        reset(publisher);
        doAnswer(call -> {
            time.addAndGet(TimeUnit.SECONDS.toNanos(3));
            throw new IllegalStateException("uncertain telemetry send");
        }).when(publisher).publish(any(), any());
        assertThatThrownBy(() -> tick(96)).hasMessage("uncertain telemetry send");
        assertThat(fleet.snapshot("R-01").battery()).isEqualTo(5);
        assertThat(fleet.snapshot("R-01").disabled()).isFalse();
        assertThat(fleet.snapshot("R-01").abortedMissions()).isEmpty();
        fleet.tick("R-01"); verify(publisher, times(1)).publish(any(), any());
        reset(publisher);
        doAnswer(call -> { time.addAndGet(TimeUnit.SECONDS.toNanos(3)); return null; })
                .when(publisher).publish(any(), any());
        tick(100);
        assertThat(fleet.snapshot("R-01").battery()).isEqualTo(4);
        assertThat(fleet.snapshot("R-01").abortedMissions()).hasSize(1);
        fleet.tick("R-01"); tick(200);
        verify(publisher, times(1)).publish(any(), any());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void alreadyLowBatteryGuardsStartIncludingEmptyRoute(boolean empty) {
        var robot = new SimulatedRobot("R-01", 0, 0);
        // Test-only state injection; production always starts at 100 and has no battery override.
        ReflectionTestUtils.setField(robot, "battery", 4);
        var command = SimulationFleetTest.command("R-01", 1, route(empty ? 0 : 1));
        var execution = new SimulatedRobot.Execution(SimulationCommand.from(command, 0, 0), null, null);
        assertThat(robot.accept(execution, time::get)).isTrue();
        assertThat(robot.snapshot().disabled()).isTrue();
        assertThat(robot.snapshot().x()).isZero();
        assertThat(robot.snapshot().abortedMissions()).extracting(a -> a.execution()).containsExactly(execution);
        robot.tick(time::get, telemetry -> { throw new AssertionError("Disabled robot moved"); });
    }

    @Test void alreadyLowBatteryTickDoesNotMoveOrStartWaitingWork() {
        var robot = new SimulatedRobot("R-01", 0, 0);
        for (int seq = 1; seq <= 2; seq++) {
            var command = SimulationFleetTest.command("R-01", seq, route(1));
            robot.accept(new SimulatedRobot.Execution(SimulationCommand.from(command, 0, 0), null, null), time::get);
        }
        ReflectionTestUtils.setField(robot, "battery", 4);
        robot.tick(time::get, telemetry -> { throw new AssertionError("Low-battery robot moved"); });
        assertThat(robot.snapshot().disabled()).isTrue();
        assertThat(robot.snapshot().abortedMissions()).hasSize(2);
        assertThat(robot.snapshot().x()).isZero();
    }
}
