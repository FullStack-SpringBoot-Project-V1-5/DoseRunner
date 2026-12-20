package tn.rnu.eniso.doserunner.dispatch;

import io.grpc.CallOptions;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import jakarta.jms.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tn.rnu.eniso.doserunner.contracts.common.*;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.grpc.*;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.contracts.robot.MissionCommand;
import tn.rnu.eniso.doserunner.dispatch.bo.*;
import tn.rnu.eniso.doserunner.dispatch.config.*;
import tn.rnu.eniso.doserunner.dispatch.facade.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "dispatch.routing.planner=native", "dispatch.messaging.relay-enabled=false"})
@DirtiesContext
class NativeRoutingIT {
    @Container static final PostgreSQLContainer DB = new PostgreSQLContainer("postgres:16.16");
    @Container static final GenericContainer<?> BROKER = ArtemisTestBroker.create();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.artemis.broker-url", NativeRoutingIT::brokerUrl);
        r.add("spring.artemis.user", () -> "c004");
        r.add("spring.artemis.password", () -> "c004-test-password");
    }
    static String brokerUrl() {
        return "tcp://" + BROKER.getHost() + ":" + BROKER.getMappedPort(61616)
                + "?callTimeout=2000&reconnectAttempts=0&initialConnectAttempts=1";
    }
    @Autowired RoutePlanner routes;
    @Autowired RoutingProperties routing;
    @Autowired FleetGrpcServer grpc;
    @Autowired ConnectionFactory factory;
    @Autowired AvroJmsMessages messages;
    @Autowired AvroMessageCodec codec;
    @Autowired JdbcTemplate jdbc;
    @Autowired OutboxRelay relay;
    @Autowired OrderValidatedFacade validated;
    @Autowired DispatchDecisionFacade decisions;

    @Test void deploymentPointsMatchAllSevenSeededWardsAndHaveRealNativeRoutes() throws Exception {
        var expected = new HashMap<String, RoutingProperties.DeliveryPoint>();
        String seeds = Files.readString(Path.of("../order-service/src/main/resources/db/migration/V2__seed_formulary.sql"));
        var matcher = Pattern.compile("\\('([A-Z0-9-]+)',\\s*'[^']*',\\s*(\\d+),\\s*(\\d+),\\s*TRUE\\)").matcher(seeds);
        while (matcher.find()) expected.put(matcher.group(1), new RoutingProperties.DeliveryPoint(
                Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3))));
        assertThat(expected).hasSize(7);
        var actual = new HashMap<String, RoutingProperties.DeliveryPoint>();
        routing.deliveryPoints().forEach((name, point) -> actual.put(name.toUpperCase(Locale.ROOT), point));
        assertThat(actual).containsExactlyInAnyOrderEntriesOf(expected);
        assertThat(routes).isInstanceOf(NativeRoutePlanner.class);
        for (var point : actual.values()) {
            var goal = new GridPoint(point.x(), point.y());
            var route = routes.plan(new GridPoint(0, 0), goal);
            assertThat(route.path().getLast()).isEqualTo(goal);
            assertThat(route.etaSeconds()).isEqualTo(route.path().size() - 1);
        }
    }

    @Test void nativeDetourFlowsThroughGrpcAndBrokerWithImmutableReplay() throws Exception {
        var event = event(new GridPoint(12, 3));
        try (var connection = factory.createConnection(); var session = connection.createSession()) {
            connection.start();
            var offers = session.createConsumer(session.createQueue(Addresses.EVENTS + "::" + Addresses.QUEUE_ORDER_SERVICE),
                    "eventType='RobotAssigned' AND orderId='" + event.getOrderId() + "'");
            var channel = NettyChannelBuilder.forAddress("127.0.0.1", grpc.port()).usePlaintext().build();
            try {
                var eta = ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.GET_ETA,
                        CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS),
                        new EtaRequest(new OrderRef(event.getOrderId()), event.getDestination(), false));
                assertThat(eta.getEtaSeconds()).isEqualTo(23);
            } finally { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
            try (var producer = session.createProducer(session.createTopic(Addresses.EVENTS))) {
                var message = messages.toMessage(session, event);
                message.setStringProperty(MessageHeaders.ORDER_ID, event.getOrderId());
                message.setStringProperty(MessageHeaders.TRACE_ID, "c016-i5");
                producer.send(message);
            }
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM dispatch_outbox WHERE order_id=?", Integer.class,
                    UUID.fromString(event.getOrderId()))).isOne());
            assertThat(relay.relayNext()).isTrue();
            var offer = offers.receive(5000);
            assertThat(offer).isNotNull();
            var assigned = messages.fromMessage(offer, RobotAssigned.class);
            assertThat(assigned.getPath()).contains(new GridPoint(10, 7));
            assertThat(assigned.getEtaSeconds()).isEqualTo(23);
            var orderId = UUID.fromString(event.getOrderId());
            byte[] original = jdbc.queryForObject("SELECT command FROM dispatch_outbox WHERE order_id=?", byte[].class, orderId);
            validated.process(event, "c016-i5");
            assertThat(jdbc.queryForObject("SELECT command FROM dispatch_outbox WHERE order_id=?", byte[].class, orderId))
                    .containsExactly(original);
            // Synthetic order-authority acceptance keeps this test inside dispatch ownership.
            decisions.process(DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString())
                    .setOrderId(event.getOrderId()).setOccurredAt(Instant.now()).setCausationEventId(assigned.getEventId())
                    .setOutcome(DispatchDecisionOutcome.ACCEPTED).setRobotId(assigned.getRobotId())
                    .setMissionId(assigned.getMissionId()).build());
            var command = codec.decode(original, MissionCommand.class);
            assertThat(command.getWaypoints()).containsExactlyElementsOf(assigned.getPath().subList(1, assigned.getPath().size()));
            assertThat(command.getWaypoints()).hasSize(23);
            assertThat(relay.relayNext()).isTrue();
            assertDelivery(session, command);
            System.out.println("C016 I5: Chouket FFM -> native 40x25 detour -> gRPC ETA=23 -> RobotAssigned 24 points -> MissionCommand 23 waypoints; immutable replay");
        }
    }

    void assertDelivery(Session session, MissionCommand expected) throws Exception {
        try (var commands = session.createConsumer(session.createQueue(Addresses.ROBOT_COMMANDS),
                "orderId='" + expected.getOrderId() + "'")) {
            var message = commands.receive(5000);
            assertThat(message).isNotNull();
            assertThat(messages.fromMessage(message, MissionCommand.class)).isEqualTo(expected);
            assertThat(message.getStringProperty(MessageHeaders.GROUP_ID)).isEqualTo(expected.getRobotId());
            assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("c016-i5");
        }
    }

    @Test void invalidNativeDestinationRollsBackAllAssignmentEffects() {
        var event = event(new GridPoint(10, 0));
        int missions = jdbc.queryForObject("SELECT count(*) FROM missions", Integer.class);
        int busy = jdbc.queryForObject("SELECT count(*) FROM robots WHERE status='BUSY'", Integer.class);
        assertThatThrownBy(() -> validated.process(event, "c016-invalid")).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM missions", Integer.class)).isEqualTo(missions);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM robots WHERE status='BUSY'", Integer.class)).isEqualTo(busy);
        UUID orderId = UUID.fromString(event.getOrderId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE order_id=?", Integer.class, orderId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_inbox WHERE event_id=?", Integer.class,
                UUID.fromString(event.getEventId()))).isZero();
    }

    static OrderValidated event(GridPoint point) {
        return OrderValidated.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(Instant.now())
                .setOrderId(UUID.randomUUID().toString()).setPharmacistId("demo-pharmacist")
                .setDestination(new Location("DEMO", null, point)).setControlled(false).build();
    }
}
