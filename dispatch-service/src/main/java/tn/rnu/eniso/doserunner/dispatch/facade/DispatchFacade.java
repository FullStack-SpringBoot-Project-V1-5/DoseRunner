package tn.rnu.eniso.doserunner.dispatch.facade;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.Arrays;
import tn.rnu.eniso.doserunner.contracts.common.*;
import tn.rnu.eniso.doserunner.contracts.grpc.*;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.dispatch.bo.RoutePlanner;
import tn.rnu.eniso.doserunner.dispatch.config.DispatchMessagingProperties;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.dispatch.bo.DispatchStrategy;
import tn.rnu.eniso.doserunner.dispatch.bo.RobotCandidate;
import tn.rnu.eniso.doserunner.dispatch.dao.*;

@Service
public class DispatchFacade {
    private final RobotRepository robots;
    private final MissionRepository missions;
    private final DispatchStrategy strategy;
    private final EntityManager entityManager;

    private final ReservationStore holds;
    private final Clock clock;
    private final RoutePlanner routes;
    private final DispatchMessagingProperties properties;
    private final AvroMessageCodec codec;

    public DispatchFacade(RobotRepository robots, MissionRepository missions,
                          DispatchStrategy strategy, EntityManager entityManager, ReservationStore holds, Clock clock,
                          RoutePlanner routes, DispatchMessagingProperties properties, AvroMessageCodec codec) {
        this.robots = robots;
        this.missions = missions;
        this.strategy = strategy;
        this.entityManager = entityManager;
        this.holds = holds; this.clock = clock; this.routes = routes; this.properties = properties; this.codec = codec;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Mission> assignMission(UUID orderId, int pickupX, int pickupY) {
        Objects.requireNonNull(orderId, "orderId");
        if (pickupX < 0 || pickupY < 0) {
            throw new IllegalArgumentException("Pickup coordinates must be nonnegative");
        }
        return assign(orderId, pickupX, pickupY, null, false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Mission> assignValidated(UUID orderId, Location destination, boolean controlled) {
        return assign(orderId, properties.pharmacyX(), properties.pharmacyY(), destination, controlled);
    }

    private Optional<Mission> assign(UUID orderId, int pickupX, int pickupY, Location destination, boolean controlled) {
        var fleet = lockFleet();
        if (holds.blocked(orderId)) throw new IllegalStateException("Initial dispatch was rejected");
        var hold = holds.find(orderId);
        if (hold.isPresent() && destination != null) checkDestination(hold.get(), destination, controlled);
        var previous = missions.findByOrderId(orderId);
        var assigned = previous.stream().filter(mission -> mission.getStatus() == MissionStatus.ASSIGNED)
                .findFirst();
        if (assigned.isPresent()) {
            return assigned;
        }
        if (!previous.isEmpty()) {
            throw new IllegalStateException("Order already has a terminal mission; explicit reassignment required");
        }
        var active = hold.filter(h -> !h.consumed() && h.expires().isAfter(now()));
        if (active.isPresent() && destination == null) throw new IllegalStateException("Reservation requires validated destination");
        var excluded = holds.heldByOthers(orderId, now());
        var candidates = fleet.stream().filter(r -> !excluded.contains(r.getId()))
                .filter(r -> active.isEmpty() || r.getId().equals(active.get().robot())).map(robot -> new RobotCandidate(robot.getId(), robot.getX(),
                robot.getY(), robot.getBattery(), robot.getStatus())).toList();
        return select(candidates, pickupX, pickupY).map(selected -> {
            Robot robot = fleet.stream().filter(candidate -> candidate.getId().equals(selected.id()))
                    .findFirst().orElseThrow();
            robot.setStatus(RobotStatus.BUSY);
            var mission = missions.save(new Mission(UUID.randomUUID(), orderId, robot, MissionStatus.ASSIGNED));
            if (hold.isPresent()) holds.consume(orderId);
            return mission;
        });
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Mission> assignReplacement(UUID orderId) {
        var fleet = lockFleet();
        var history = missions.findByOrderId(orderId);
        var active = history.stream().filter(m -> m.getStatus() == MissionStatus.ASSIGNED).findFirst();
        if (active.isPresent()) return active;
        if (history.size() >= 3) return Optional.empty();
        if (history.isEmpty() || history.stream().anyMatch(m -> m.getStatus() != MissionStatus.ABORTED))
            throw new IllegalStateException("Replacement requires aborted mission history");
        var excluded = holds.heldByOthers(orderId, now());
        var candidates = fleet.stream().filter(r -> !excluded.contains(r.getId()))
            .map(r -> new RobotCandidate(r.getId(), r.getX(), r.getY(), r.getBattery(), r.getStatus())).toList();
        return select(candidates, properties.pharmacyX(), properties.pharmacyY()).map(selected -> {
            var robot = fleet.stream().filter(r -> r.getId().equals(selected.id())).findFirst().orElseThrow();
            robot.setStatus(RobotStatus.BUSY);
            return missions.save(new Mission(UUID.randomUUID(), orderId, robot, MissionStatus.ASSIGNED));
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void abort(UUID orderId, UUID missionId, String robotId) {
        var fleet = lockFleet();
        var mission = missions.findById(missionId).orElseThrow();
        entityManager.refresh(mission);
        if (!mission.getOrderId().equals(orderId) || !mission.getRobot().getId().equals(robotId))
            throw new IllegalArgumentException("Conflicting abort binding");
        if (mission.getStatus() != MissionStatus.ASSIGNED) return;
        mission.setStatus(MissionStatus.ABORTED);
        fleet.stream().filter(r -> r.getId().equals(robotId)).findFirst().orElseThrow().setStatus(RobotStatus.OFFLINE);
        entityManager.flush();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean complete(UUID orderId, String robotId) {
        var fleet = lockFleet();
        var history = missions.findByOrderId(orderId);
        var active = history.stream().filter(m -> m.getStatus() == MissionStatus.ASSIGNED).findFirst();
        if (active.isEmpty()) {
            if (history.stream().anyMatch(m -> m.getStatus() == MissionStatus.COMPLETED
                    && m.getRobot().getId().equals(robotId))) return false;
            throw new IllegalStateException("No active mission to complete for order " + orderId);
        }
        var mission = active.get();
        if (!mission.getRobot().getId().equals(robotId))
            throw new IllegalArgumentException("Delivery robot does not match the active mission");
        mission.setStatus(MissionStatus.COMPLETED);
        entityManager.flush();
        var robot = fleet.stream().filter(r -> r.getId().equals(robotId)).findFirst().orElseThrow();
        boolean busy = missions.findByStatusOrderByIdAsc(MissionStatus.ASSIGNED).stream()
            .anyMatch(other -> other.getRobot().getId().equals(robotId));
        if (!busy && robot.getStatus() == RobotStatus.BUSY) robot.setStatus(RobotStatus.IDLE);
        return true;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public EtaReply getEta(EtaRequest request) {
        var order = validate(request.getOrder(), request.getDestination());
        var route = route(request.getDestination());
        var excluded = holds.heldByOthers(order, now());
        var candidates = robots.findAll().stream().filter(r -> !excluded.contains(r.getId()))
            .map(r -> new RobotCandidate(r.getId(), r.getX(), r.getY(), r.getBattery(), r.getStatus())).toList();
        var selected = select(candidates, properties.pharmacyX(), properties.pharmacyY());
        return new EtaReply(request.getOrder(), selected.isPresent(), selected.isPresent() ? route.etaSeconds() : null,
            selected.map(r -> new RobotRef(r.id())).orElse(null));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReserveReply reserve(ReserveRequest request) {
        UUID order = validate(request.getOrder(), request.getDestination());
        if (request.getHoldSeconds() <= 0) throw new IllegalArgumentException("holdSeconds must be positive");
        var fleet = lockFleet();
        if (holds.blocked(order)) return reply(request, null, null, "Initial dispatch was rejected");
        var history = missions.findByOrderId(order);
        var hold = holds.find(order);
        if (hold.isPresent() && !Arrays.equals(hold.get().request(), codec.encode(request)))
            throw new IllegalStateException("Conflicting reservation request");
        if (!history.isEmpty()) {
            var assigned = history.stream().filter(m -> m.getStatus() == MissionStatus.ASSIGNED).findFirst()
                .orElseThrow(() -> new IllegalStateException("Terminal mission requires explicit reassignment"));
            return reply(request, assigned.getRobot().getId(), hold.map(ReservationStore.Hold::eta)
                .orElseGet(() -> route(request.getDestination()).etaSeconds()), null);
        }
        if (hold.isPresent()) {
            var h = hold.get();
            return h.expires().isAfter(now()) ? reply(request, h.robot(), h.eta(), null)
                : reply(request, null, null, "Reservation expired");
        }
        var route = route(request.getDestination());
        var now = now();
        var excluded = holds.heldByOthers(order, now);
        var candidates = fleet.stream().filter(r -> !excluded.contains(r.getId()))
            .map(r -> new RobotCandidate(r.getId(), r.getX(), r.getY(), r.getBattery(), r.getStatus())).toList();
        var selected = select(candidates, properties.pharmacyX(), properties.pharmacyY());
        if (selected.isEmpty()) return reply(request, null, null, "No eligible idle robot");
        String robot = selected.get().id();
        holds.insert(new ReservationStore.Hold(order, robot, codec.encode(request), codec.encode(request.getDestination()),
            request.getControlled(), route.etaSeconds(), now.plusSeconds(request.getHoldSeconds()), false));
        return reply(request, robot, route.etaSeconds(), null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void releaseUnaccepted(UUID orderId, UUID missionId) {
        var fleet = lockFleet();
        holds.release(orderId);
        if (missionId == null) return;
        var mission = missions.findById(missionId).orElseThrow();
        entityManager.refresh(mission);
        if (!mission.getOrderId().equals(orderId) || mission.getStatus() != MissionStatus.ASSIGNED)
            throw new IllegalStateException("Reservation no longer belongs to an unaccepted mission");
        mission.setStatus(MissionStatus.ABORTED);
        entityManager.flush();
        var robot = fleet.stream().filter(r -> r.getId().equals(mission.getRobot().getId())).findFirst().orElseThrow();
        boolean active = missions.findByStatusOrderByIdAsc(MissionStatus.ASSIGNED).stream()
            .anyMatch(other -> other.getRobot().getId().equals(robot.getId()));
        if (!active && robot.getStatus() == RobotStatus.BUSY) robot.setStatus(RobotStatus.IDLE);
    }

    private Optional<RobotCandidate> select(java.util.List<RobotCandidate> candidates, int pickupX, int pickupY) {
        var counts = strategy.requiresWorkload() ? missions.outstandingCounts().stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(MissionRepository.OutstandingCount::getRobotId,
                        MissionRepository.OutstandingCount::getAssignedCount)) : java.util.Map.<String, Long>of();
        return strategy.select(candidates, pickupX, pickupY, counts);
    }

    private java.util.List<Robot> lockFleet() {
        // shortcut: serialize the small fleet, revisit locking when throughput matters.
        var fleet = robots.lockFleet();
        fleet.forEach(entityManager::refresh);
        return fleet;
    }
    private java.time.Instant now() {
        // Match PostgreSQL timestamp precision at the expiry boundary.
        return clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }
    private UUID validate(OrderRef order, Location destination) {
        if (order == null || order.getOrderId() == null || destination == null || destination.getPoint() == null
            || destination.getWard() == null || destination.getWard().isBlank())
            throw new IllegalArgumentException("Missing order or destination");
        if (destination.getPoint().getX() < 0 || destination.getPoint().getY() < 0)
            throw new IllegalArgumentException("Grid coordinates must be nonnegative");
        return OrderValidatedFacade.uuid(order.getOrderId());
    }
    private RoutePlanner.Route route(Location destination) {
        return routes.plan(new GridPoint(properties.pharmacyX(), properties.pharmacyY()), destination.getPoint());
    }
    private void checkDestination(ReservationStore.Hold hold, Location destination, boolean controlled) {
        if (hold.controlled() != controlled || !Arrays.equals(hold.destination(), codec.encode(destination)))
            throw new IllegalStateException("Validated order conflicts with reservation");
    }
    private ReserveReply reply(ReserveRequest request, String robot, Integer eta, String reason) {
        return new ReserveReply(request.getOrder(), robot != null, robot == null ? null : new RobotRef(robot), eta, reason);
    }

}
