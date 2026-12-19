package tn.rnu.eniso.doserunner.robotsim.facade;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tn.rnu.eniso.doserunner.contracts.robot.MissionCommand;
import tn.rnu.eniso.doserunner.robotsim.bo.*;
import tn.rnu.eniso.doserunner.robotsim.messaging.TelemetryPublisher;
import tn.rnu.eniso.doserunner.robotsim.messaging.MissionAbortedPublisher;

@Service
public class SimulationFleet {
    private final Map<String, SimulatedRobot> robots;
    private final TelemetryPublisher publisher;
    private final MissionAbortedPublisher abortPublisher;
    // shortcut: pending aborts and sent markers are volatile; add storage before crash-safe recovery.
    private final Map<String, AbortDelivery> abortDeliveries = new ConcurrentHashMap<>();
    private static final class AbortDelivery {
        MissionAbortedPublisher.Publication publication;
        boolean sent, attempted;
        int failures;
        long due;
    }
    private final LongSupplier clock;
    private final int pharmacyX, pharmacyY;
    private final boolean scheduling;
    private ScheduledExecutorService executor;
    private volatile boolean closed;

    public SimulationFleet(TelemetryPublisher publisher, MissionAbortedPublisher abortPublisher, LongSupplier clock,
            @Value("${sim.pharmacy-x:0}") int x, @Value("${sim.pharmacy-y:0}") int y,
            @Value("${sim.scheduling-enabled:true}") boolean scheduling) {
        if (x < 0 || y < 0) throw new IllegalArgumentException("Invalid pharmacy coordinates");
        this.publisher = publisher; this.abortPublisher = abortPublisher; this.clock = clock;
        pharmacyX = x; pharmacyY = y; this.scheduling = scheduling;
        var fleet = new LinkedHashMap<String, SimulatedRobot>();
        for (String id : List.of("R-01", "R-02", "R-03")) fleet.put(id, new SimulatedRobot(id, x, y));
        robots = Collections.unmodifiableMap(fleet);
    }
    @PostConstruct public void start() {
        if (!scheduling) return;
        executor = Executors.newScheduledThreadPool(3);
        for (String id : robots.keySet()) executor.scheduleWithFixedDelay(() -> {
            try { tick(id); }
            catch (RuntimeException error) {
                org.slf4j.LoggerFactory.getLogger(SimulationFleet.class).error("Publication failed for {}; pending work retained for retry", id, error);
            }
        }, 50, 50, TimeUnit.MILLISECONDS);
    }
    public boolean accept(MissionCommand command, String trace, String correlation) {
        var copy = SimulationCommand.from(command, pharmacyX, pharmacyY);
        return robot(copy.robotId()).accept(new SimulatedRobot.Execution(copy, trace, correlation), clock);
    }
    public void tick(String id) {
        var robot = robot(id);
        synchronized (robot) {
            if (closed) return;
            var execution = robot.active();
            robot.tick(clock, telemetry -> publisher.publish(telemetry, execution));
            publishAborts(robot);
        }
    }
    private void publishAborts(SimulatedRobot robot) {
        RuntimeException failure = null;
        for (var abort : robot.snapshot().abortedMissions()) {
            if (closed || Thread.currentThread().isInterrupted()) break;
            var delivery = abortDeliveries.computeIfAbsent(abort.eventId(), ignored -> new AbortDelivery());
            if (delivery.sent || delivery.attempted && clock.getAsLong() - delivery.due < 0) continue;
            try {
                if (delivery.publication == null) delivery.publication = abortPublisher.prepare(abort);
                if (closed || Thread.currentThread().isInterrupted()) break;
                abortPublisher.publish(delivery.publication);
                delivery.sent = true;
            } catch (RuntimeException error) {
                delivery.due = clock.getAsLong() + TimeUnit.SECONDS.toNanos(1L << delivery.failures);
                delivery.failures = Math.min(delivery.failures + 1, 3);
                delivery.attempted = true;
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }
    private SimulatedRobot robot(String id) {
        var robot = robots.get(id);
        if (robot == null) throw new IllegalArgumentException("Unknown robot: " + id);
        return robot;
    }
    public SimulatedRobot.Snapshot snapshot(String id) { return robot(id).snapshot(); }
    public SimulatedRobot.Snapshot setBattery(String id, int level) {
        var robot = robot(id);
        robot.setBattery(level);
        org.slf4j.LoggerFactory.getLogger(SimulationFleet.class).warn("Operator control: battery of {} forced to {}", id, level);
        return robot.snapshot();
    }
    @PreDestroy public void close() {
        closed = true;
        if (executor != null) executor.shutdownNow();
        robots.values().forEach(SimulatedRobot::stop);
    }
}
