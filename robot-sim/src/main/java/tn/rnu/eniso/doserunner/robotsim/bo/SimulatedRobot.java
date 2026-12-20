package tn.rnu.eniso.doserunner.robotsim.bo;

import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import tn.rnu.eniso.doserunner.contracts.robot.RobotTelemetry;

/** All state and telemetry I/O for one robot are serialized on this monitor. */
public final class SimulatedRobot {
    public record Execution(SimulationCommand command, String traceId, String correlationId) { }
    public record AbortedMission(Execution execution, String eventId, Instant occurredAt, String detail) { }
    public record Snapshot(int x, int y, int battery, String activeMission, int lastAcceptedSeq,
            boolean waiting, boolean disabled, List<AbortedMission> abortedMissions) { }
    private static final long SECOND = 1_000_000_000L;
    private final String id;
    private final int pharmacyX, pharmacyY;
    // shortcut: replay history is lost on restart, add durable receipts before crash-safe execution.
    private final Map<UUID, SimulationCommand> accepted = new HashMap<>();
    private int x, y, battery = 100, lastSeq, index, failures;
    private long due;
    private Execution active, waiting;
    private boolean stopped, disabled;
    // shortcut: abort records are volatile; add storage before crash-safe recovery.
    private List<AbortedMission> abortedMissions = List.of();

    public SimulatedRobot(String id, int pharmacyX, int pharmacyY) {
        this.id = id; this.pharmacyX = pharmacyX; this.pharmacyY = pharmacyY;
        x = pharmacyX; y = pharmacyY;
    }
    public synchronized boolean accept(Execution execution, LongSupplier clock) {
        long now = clock.getAsLong();
        var c = execution.command();
        if (stopped) throw new IllegalStateException("Simulator stopped");
        if (!id.equals(c.robotId())) throw new IllegalArgumentException("Wrong robot");
        var missionId = UUID.fromString(c.missionId());
        var old = accepted.get(missionId);
        if (old != null) {
            if (old.equals(c)) return false;
            throw new IllegalArgumentException("Conflicting mission replay");
        }
        if (c.seq() <= lastSeq) throw new IllegalArgumentException("Unrecognized stale sequence");
        if (disabled) throw new IllegalStateException("Robot disabled after low-battery breakdown");
        if (active != null && waiting != null) throw new IllegalStateException("Robot waiting slot full");
        accepted.put(missionId, c); lastSeq = c.seq();
        if (active == null) start(execution, now); else waiting = execution;
        return true;
    }
    private void start(Execution execution, long now) {
        active = execution;
        if (battery < 5) { breakdown(); return; }
        x = pharmacyX; y = pharmacyY; index = 0; failures = 0;
        due = now + SECOND;
        if (execution.command().waypoints().isEmpty()) complete(now);
    }
    public synchronized void tick(LongSupplier clock, Consumer<RobotTelemetry> publish) {
        long now = clock.getAsLong();
        if (stopped || disabled || active == null) return;
        if (battery < 5) { breakdown(); return; }
        if (now < due) return;
        var cell = active.command().waypoints().get(index);
        var telemetry = RobotTelemetry.newBuilder().setRobotId(id).setX(cell.x()).setY(cell.y()).setBattery(Math.max(0, battery - 1)).build();
        try {
            publish.accept(telemetry);
        } catch (RuntimeException error) {
            due = clock.getAsLong() + SECOND * (1L << failures);
            failures = Math.min(failures + 1, 3);
            throw error;
        }
        x = cell.x(); y = cell.y(); battery = telemetry.getBattery(); index++; failures = 0;
        long finished = clock.getAsLong();
        due = finished + SECOND;
        if (battery < 5) { breakdown(); return; }
        if (index == active.command().waypoints().size()) complete(finished);
    }
    private void breakdown() {
        disabled = true;
        var aborted = new ArrayList<AbortedMission>();
        var occurredAt = Instant.now();
        aborted.add(new AbortedMission(active, UUID.randomUUID().toString(), occurredAt,
                "LOW_BATTERY: active mission stopped at battery " + battery));
        if (waiting != null) aborted.add(new AbortedMission(waiting, UUID.randomUUID().toString(), occurredAt,
                "LOW_BATTERY: waiting mission never started; robot disabled at battery " + battery));
        abortedMissions = List.copyOf(aborted);
        active = null; waiting = null;
        for (var abort : abortedMissions) org.slf4j.LoggerFactory.getLogger(SimulatedRobot.class).warn(
                "Local abort {} robot={} mission={} order={} traceId={} correlationId={} detail={}; MissionAborted pending publication",
                abort.eventId(), id, abort.execution().command().missionId(), abort.execution().command().orderId(),
                abort.execution().traceId(), abort.execution().correlationId(), abort.detail());
    }
    private void complete(long now) {
        org.slf4j.LoggerFactory.getLogger(SimulatedRobot.class).info("Mission {} completed by {} traceId={} correlationId={}",
                active.command().missionId(), id, active.traceId(), active.correlationId());
        active = null;
        if (waiting != null) { var next = waiting; waiting = null; start(next, now); }
    }
    public synchronized Execution active() { return active; }
    public synchronized Snapshot snapshot() {
        return new Snapshot(x, y, battery, active == null ? null : active.command().missionId(), lastSeq,
                waiting != null, disabled, abortedMissions);
    }
    public synchronized void setBattery(int level) {
        if (level < 0 || level > 100) throw new IllegalArgumentException("Battery level must be between 0 and 100");
        if (disabled) throw new IllegalStateException("Robot disabled after low-battery breakdown");
        battery = level;
    }
    public synchronized void stop() { stopped = true; active = null; waiting = null; }
}
