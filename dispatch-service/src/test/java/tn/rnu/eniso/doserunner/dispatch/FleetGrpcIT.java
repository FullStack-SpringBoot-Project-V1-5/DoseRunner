package tn.rnu.eniso.doserunner.dispatch;

import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tn.rnu.eniso.doserunner.contracts.common.*;
import tn.rnu.eniso.doserunner.contracts.grpc.*;
import tn.rnu.eniso.doserunner.contracts.events.OrderValidated;
import tn.rnu.eniso.doserunner.dispatch.config.FleetGrpcServer;
import tn.rnu.eniso.doserunner.dispatch.bo.RoutePlanner;
import tn.rnu.eniso.doserunner.dispatch.facade.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {"spring.datasource.hikari.pool-name=C015FleetPool", "dispatch.grpc.port=0"})
@DirtiesContext
class FleetGrpcIT extends PostgresTestSupport {
    @Autowired FleetGrpcServer server;
    @Autowired DispatchFacade fleet;
    @Autowired OrderValidatedFacade validated;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean Clock clock;
    @MockitoSpyBean RoutePlanner routes;
    ManagedChannel channel;
    final Instant now = Instant.parse("2026-11-30T10:00:00Z");

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM dispatch_inbox");
        jdbc.update("DELETE FROM dispatch_outbox");
        jdbc.update("DELETE FROM fleet_reservations");
        jdbc.update("DELETE FROM missions");
        jdbc.update("DELETE FROM dispatch_command_sequence");
        jdbc.update("UPDATE robots SET status='IDLE', battery=100, x=0, y=0");
        when(clock.instant()).thenReturn(now);
        channel = NettyChannelBuilder.forAddress("127.0.0.1", server.port()).usePlaintext().build();
    }
    @AfterEach void close() throws Exception { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
    ReserveRequest request() { return new ReserveRequest(new OrderRef(UUID.randomUUID().toString()),
        new Location("WARD", "1", new GridPoint(3, 4)), false, 120); }
    ReserveReply reserve(ReserveRequest r) {
        return ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.RESERVE_ROBOT,
            CallOptions.DEFAULT.withDeadlineAfter(15, TimeUnit.SECONDS), r);
    }
    EtaReply eta(ReserveRequest r) {
        return ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.GET_ETA, CallOptions.DEFAULT,
            new EtaRequest(r.getOrder(), r.getDestination(), r.getControlled()));
    }
    OrderValidated event(ReserveRequest r) {
        return new OrderValidated(UUID.randomUUID().toString(), now, r.getOrder().getOrderId(), "pharmacist",
            r.getDestination(), r.getControlled());
    }
    int count(String table) { return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class); }

    @Test void etaUsesRouteAndIsReadOnlyAndReservationDoesNotDispatch() {
        var r = request();
        assertThat(eta(r).getEtaSeconds()).isEqualTo(7);
        assertThat(count("fleet_reservations")).isZero();
        assertThat(count("missions")).isZero();
        var reply = reserve(r);
        assertThat(reply.getReserved()).isTrue();
        assertThat(reply.getRobot().getRobotId()).isEqualTo("R-01");
        assertThat(count("missions")).isZero();
        assertThat(count("dispatch_outbox")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM robots WHERE status='IDLE'", Integer.class)).isEqualTo(3);
    }
    @Test void identicalRetryKeepsExpiryAndConflictsAreRejected() {
        var r = request(); var first = reserve(r);
        var expiry = jdbc.queryForObject("SELECT expires_at FROM fleet_reservations", java.sql.Timestamp.class);
        when(clock.instant()).thenReturn(now.plusSeconds(60));
        assertThat(reserve(r)).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT expires_at FROM fleet_reservations", java.sql.Timestamp.class)).isEqualTo(expiry);
        r.setControlled(true);
        assertStatus(() -> reserve(r), Status.Code.FAILED_PRECONDITION);
        r.setControlled(false); r.setHoldSeconds(121);
        assertStatus(() -> reserve(r), Status.Code.FAILED_PRECONDITION);
        r.setHoldSeconds(120); r.setDestination(new Location("OTHER", null, new GridPoint(3,4)));
        assertStatus(() -> reserve(r), Status.Code.FAILED_PRECONDITION);
    }
    @Test void storedReservationRepliesSurviveRoutingFailureBeforeAndAfterConsumption() {
        var r = request(); var first = reserve(r);
        var expiry = jdbc.queryForObject("SELECT expires_at FROM fleet_reservations", java.sql.Timestamp.class);
        doThrow(new RuntimeException("synthetic routing outage")).when(routes).plan(any(), any());
        assertThat(reserve(r)).isEqualTo(first);
        var conflicting = ReserveRequest.newBuilder(r).setControlled(true).build();
        assertStatus(() -> reserve(conflicting), Status.Code.FAILED_PRECONDITION);
        when(clock.instant()).thenReturn(now.plusSeconds(120));
        var expired = reserve(r);
        assertThat(expired.getReserved()).isFalse();
        assertThat(expired.getReason()).isEqualTo("Reservation expired");
        assertThat(jdbc.queryForObject("SELECT expires_at FROM fleet_reservations", java.sql.Timestamp.class)).isEqualTo(expiry);
        // Consume the existing hold with the real planner, then make routing unavailable again.
        org.mockito.Mockito.reset(routes);
        when(clock.instant()).thenReturn(now);
        validated.process(event(r), "consume");
        doThrow(new RuntimeException("synthetic routing outage")).when(routes).plan(any(), any());
        assertThat(reserve(r)).isEqualTo(first);
        assertThat(count("missions")).isOne();
        assertThat(count("fleet_reservations")).isOne();
    }
    @Test void newRoutingFailureRollsBackMissionHoldConsumptionAndPublication() {
        var r = request(); var first = reserve(r);
        doThrow(new RuntimeException("synthetic routing outage")).when(routes).plan(any(), any());
        assertThatThrownBy(() -> validated.process(event(r), "failed-route")).hasMessage("synthetic routing outage");
        for (String table : List.of("missions", "dispatch_inbox", "dispatch_outbox", "dispatch_command_sequence"))
            assertThat(count(table)).as(table).isZero();
        assertThat(jdbc.queryForObject("SELECT consumed FROM fleet_reservations", Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM robots WHERE status='BUSY'", Integer.class)).isZero();
        assertThat(reserve(r)).isEqualTo(first);
        assertStatus(() -> reserve(request()), Status.Code.INTERNAL);
        assertStatus(() -> eta(request()), Status.Code.INTERNAL);
        assertThat(count("fleet_reservations")).isOne();
    }
    @Test void exactExpiryReleasesRobotWithoutCleanupAndNeverRenews() {
        jdbc.update("UPDATE robots SET status='OFFLINE' WHERE id <> 'R-01'");
        var r = request(); reserve(r);
        when(clock.instant()).thenReturn(now.plusSeconds(120).minusNanos(1));
        assertThat(reserve(r).getReserved()).isTrue();
        assertThat(eta(request()).getAvailable()).isFalse();
        when(clock.instant()).thenReturn(now.plusSeconds(120));
        assertThat(reserve(r).getReserved()).isFalse();
        assertThat(eta(request()).getAvailable()).isTrue();
        assertThat(reserve(request()).getReserved()).isTrue();
        assertThat(count("fleet_reservations")).isEqualTo(2);
    }
    @Test void c005ConsumesSameRobotAndKeepsDedupAndOutbox() {
        var r = request(); var reply = reserve(r); var e = event(r);
        validated.process(e, "trace-c015"); validated.process(e, "trace-c015");
        assertThat(count("missions")).isOne(); assertThat(count("dispatch_outbox")).isOne();
        assertThat(count("dispatch_inbox")).isOne();
        assertThat(reserve(r).getRobot()).isEqualTo(reply.getRobot());
        assertThat(jdbc.queryForObject("SELECT consumed FROM fleet_reservations", Boolean.class)).isTrue();
    }
    @Test void conflictingValidationRollsBackWithoutConsumingHold() {
        var r = request(); reserve(r); var e = event(r); e.setControlled(true);
        assertThatThrownBy(() -> validated.process(e, "trace")).isInstanceOf(IllegalStateException.class);
        e.setControlled(false); e.setDestination(new Location("WRONG", null, new GridPoint(1,1)));
        assertThatThrownBy(() -> validated.process(e, "trace")).isInstanceOf(IllegalStateException.class);
        assertThat(count("missions")).isZero(); assertThat(count("dispatch_outbox")).isZero();
        assertThat(count("dispatch_inbox")).isZero();
        assertThat(jdbc.queryForObject("SELECT consumed FROM fleet_reservations", Boolean.class)).isFalse();
    }
    @Test void assignedAndTerminalHistoryNeverCreateAnotherHold() {
        var r = request(); validated.process(event(r), "trace");
        assertThat(reserve(r).getReserved()).isTrue(); assertThat(count("fleet_reservations")).isZero();
        jdbc.update("UPDATE missions SET status='COMPLETED'");
        assertStatus(() -> reserve(r), Status.Code.FAILED_PRECONDITION);
        assertThat(count("fleet_reservations")).isZero();
    }
    @Test void concurrentDuplicatesAndCompetingOrdersCannotDoubleBook() throws Exception {
        jdbc.update("UPDATE robots SET status='OFFLINE' WHERE id <> 'R-01'");
        var r = request();
        try (var executor = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<Future<ReserveReply>>();
            for (int i=0; i<8; i++) futures.add(executor.submit(() -> reserve(r)));
            for (var f : futures) assertThat(f.get(20, TimeUnit.SECONDS).getRobot().getRobotId()).isEqualTo("R-01");
        }
        assertThat(count("fleet_reservations")).isOne();
        assertThat(reserve(request()).getReserved()).isFalse();
    }
    @Test void reservationAndArtemisProcessingRaceCreatesOneMission() throws Exception {
        var r = request(); var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> { start.await(); return reserve(r); });
            var b = executor.submit(() -> { start.await(); validated.process(event(r), "race"); return true; });
            start.countDown(); b.get(20, TimeUnit.SECONDS);
            assertThat(a.get(20, TimeUnit.SECONDS).getRobot().getRobotId())
                .isEqualTo(jdbc.queryForObject("SELECT robot_id FROM missions", String.class));
        }
        assertThat(count("missions")).isOne(); assertThat(count("dispatch_outbox")).isOne();
    }
    @Test void rollbackRetainsHoldAndUnavailabilityDoesNotCreateState() {
        var r = request(); reserve(r);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            validated.process(event(r), "rollback"); tx.setRollbackOnly();
        });
        assertThat(count("missions")).isZero(); assertThat(count("dispatch_outbox")).isZero();
        assertThat(jdbc.queryForObject("SELECT consumed FROM fleet_reservations", Boolean.class)).isFalse();
        jdbc.update("UPDATE robots SET status='OFFLINE'");
        assertThat(reserve(request()).getReserved()).isFalse();
        assertThat(eta(request()).getEtaSeconds()).isNull();
    }
    @Test void invalidRequestReturnsInvalidArgument() {
        var r = request(); r.setHoldSeconds(0); assertStatus(() -> reserve(r), Status.Code.INVALID_ARGUMENT);
        r.setHoldSeconds(120); r.getOrder().setOrderId("bad");
        assertStatus(() -> reserve(r), Status.Code.INVALID_ARGUMENT);
        final var invalid = request(); invalid.getDestination().getPoint().setX(-1); assertStatus(() -> eta(invalid), Status.Code.INVALID_ARGUMENT);
    }
    @Test void heldRobotMustRemainEligibleAndExpiredHoldDoesNotForceOldRobot() {
        var r = request(); reserve(r);
        jdbc.update("UPDATE robots SET status='OFFLINE' WHERE id='R-01'");
        assertThatThrownBy(() -> validated.process(event(r), "ineligible")).isInstanceOf(IllegalStateException.class);
        assertThat(count("missions")).isZero();
        when(clock.instant()).thenReturn(now.plusSeconds(120));
        validated.process(event(r), "expired");
        assertThat(jdbc.queryForObject("SELECT robot_id FROM missions", String.class)).isEqualTo("R-02");
    }
    @Test void directAssignmentCannotStealHoldOrBypassConsistency() {
        jdbc.update("UPDATE robots SET status='OFFLINE' WHERE id <> 'R-01'");
        var r = request(); reserve(r);
        assertThat(fleet.assignMission(UUID.randomUUID(), 0, 0)).isEmpty();
        assertThatThrownBy(() -> fleet.assignMission(UUID.fromString(r.getOrder().getOrderId()), 0, 0))
            .isInstanceOf(IllegalStateException.class);
        assertThat(count("missions")).isZero();
    }

    @Test void concurrentDifferentReservationsExcludeEachOthersRobots() throws Exception {
        try (var executor = Executors.newFixedThreadPool(3)) {
            var start = new CountDownLatch(1);
            var futures = new ArrayList<Future<ReserveReply>>();
            for (int i=0; i<3; i++) {
                var r = request();
                futures.add(executor.submit(() -> { start.await(); return reserve(r); }));
            }
            start.countDown(); var ids = new HashSet<String>();
            for (var f : futures) ids.add(f.get(20, TimeUnit.SECONDS).getRobot().getRobotId());
            assertThat(ids).hasSize(3);
            assertThat(count("missions")).isZero();
        }
    }

    @Test void persistedHoldSurvivesNewApplicationContext() throws Exception {
        when(clock.instant()).thenReturn(Instant.now());
        var r = request(); var first = reserve(r);
        try (var recovered = new org.springframework.boot.builder.SpringApplicationBuilder(DispatchServiceApplication.class)
            .web(org.springframework.boot.WebApplicationType.NONE)
            .run("--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--dispatch.grpc.port=0", "--dispatch.messaging.listener-enabled=false",
                "--dispatch.messaging.relay-enabled=false")) {
            var port = recovered.getBean(FleetGrpcServer.class).port();
            var restartedChannel = NettyChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build();
            try {
                assertThat(ClientCalls.blockingUnaryCall(restartedChannel, FleetServiceDescriptors.RESERVE_ROBOT,
                    CallOptions.DEFAULT, r)).isEqualTo(first);
                assertThat(count("fleet_reservations")).isOne();
            } finally { restartedChannel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
        }
    }

    static void assertStatus(Runnable call, Status.Code status) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(StatusRuntimeException.class,
            e -> assertThat(e.getStatus().getCode()).isEqualTo(status));
    }
}
