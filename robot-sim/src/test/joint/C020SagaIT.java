package tn.rnu.eniso.doserunner.order;

import jakarta.jms.*;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.contracts.robot.MissionCommand;
import tn.rnu.eniso.doserunner.order.facade.*;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.support.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

/** Copied only into a disposable archive of Chbel's revision by run-joint.py. */
@SpringBootTest
class C020SagaIT extends ContainersSupport {
    private final String tracePrefix = "c020-joint-" + UUID.randomUUID();
    @Autowired ConnectionFactory factory;
    @Autowired AvroJmsMessages messages;
    @Autowired OrderFacade orders;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean DispatchArbitrationFacade arbitration;

    @Test void activeAndAcceptedWaitingAbortBeforePickupAndDuplicateHasNoAdditionalEffect() throws Exception {
        verifyBreakdown(false);
    }
    @Test void abortAfterPickupRequiresManualDeliveryAndDoesNotRestoreConsumedStock() throws Exception {
        verifyBreakdown(true);
    }
    private void verifyBreakdown(boolean pickedUp) throws Exception {
        var clock = new AtomicLong();
        var template = new JmsTemplate(factory);
        template.setPubSubDomain(true); template.setExplicitQosEnabled(true);
        template.setDeliveryMode(DeliveryMode.PERSISTENT); template.setSessionTransacted(true);
        // Reuse compiled simulator classes without adding a production order -> simulator dependency.
        try (var loader = new URLClassLoader(new java.net.URL[]{Path.of(System.getProperty("c020.sim.classes")).toUri().toURL()},
                     getClass().getClassLoader());
             var connection = factory.createConnection(); var session = connection.createSession()) {
            var telemetryType = loader.loadClass("tn.rnu.eniso.doserunner.robotsim.messaging.TelemetryPublisher");
            var abortType = loader.loadClass("tn.rnu.eniso.doserunner.robotsim.messaging.MissionAbortedPublisher");
            var fleetType = loader.loadClass("tn.rnu.eniso.doserunner.robotsim.facade.SimulationFleet");
            var telemetry = telemetryType.getConstructor(JmsTemplate.class, AvroJmsMessages.class).newInstance(template, messages);
            var abortPublisher = abortType.getConstructor(JmsTemplate.class, AvroMessageCodec.class)
                    .newInstance(template, AvroMessageCodec.forContracts());
            var fleet = fleetType.getConstructor(telemetryType, abortType, LongSupplier.class, int.class, int.class, boolean.class)
                    .newInstance(telemetry, abortPublisher, (LongSupplier) clock::get, 0, 0, false);
            connection.start();
            try (var aborts = session.createConsumer(session.createQueue(Addresses.fqqn(Addresses.EVENTS,
                         Addresses.QUEUE_CUSTODY_SERVICE)), "eventType='MissionAborted' AND traceId LIKE '" + tracePrefix + "%'")) {
                var stock = new TestStock(jdbc);
                var commands = new ArrayList<MissionCommand>();
                var drugs = new ArrayList<String>();
                for (int seq = 1; seq <= (pickedUp ? 1 : 2); seq++) {
                    var drug = stock.newDrug(false, 10); drugs.add(drug);
                    var placed = orders.place(new PlaceOrderCommand("P-C020-SYNTHETIC", drug, 2, "CARDIO-2", "214"), "u-nurse");
                    orders.validate(placed.id(), "u-pharma");
                    var path = new ArrayList<GridPoint>();
                    for (int i = 1; i <= 97; i++) path.add(new GridPoint(i, 0));
                    var mission = UUID.randomUUID().toString();
                    var assigned = RobotAssigned.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(Instant.now())
                            .setOrderId(placed.id().toString()).setRobotId("R-01").setMissionId(mission)
                            .setEtaSeconds(97).setPath(path).build();
                    send(session, assigned, placed.id());
                    await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                        assertThat(orders.get(placed.id()).status()).isEqualTo(OrderStatus.ASSIGNED);
                        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_race WHERE order_id=? AND outcome='ACCEPTED' AND mission_id=?",
                                Integer.class, placed.id(), mission)).isEqualTo(1);
                    });
                    // The fixture supplies commands only after the exact durable acceptance exists.
                    var command = MissionCommand.newBuilder().setOrderId(placed.id().toString()).setRobotId("R-01")
                            .setMissionId(mission).setSeq(seq).setWaypoints(path).setCompartmentCode("C1")
                            .setIssuedAt(Instant.now()).build();
                    commands.add(command);
                    fleetType.getMethod("accept", MissionCommand.class, String.class, String.class)
                            .invoke(fleet, command, tracePrefix + "-" + seq, "c020-correlation-" + seq);
                    if (pickedUp) {
                        send(session, PickupConfirmed.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(Instant.now())
                                .setOrderId(placed.id().toString()).setRobotId("R-01").setPharmacistId("u-pharma").build(), placed.id());
                        await().atMost(Duration.ofSeconds(15)).until(() -> orders.get(placed.id()).status() == OrderStatus.PICKED_UP);
                    }
                }
                for (int second = 1; second <= 96; second++) {
                    clock.set(TimeUnit.SECONDS.toNanos(second)); fleetType.getMethod("tick", String.class).invoke(fleet, "R-01");
                }
                for (int i = 0; i < commands.size(); i++) {
                    var command = commands.get(i); var order = UUID.fromString(command.getOrderId());
                    var message = aborts.receive(5000); assertThat(message).isNotNull();
                    var abort = messages.fromMessage(message, MissionAborted.class);
                    assertThat(abort.getMissionId()).isEqualTo(command.getMissionId());
                    assertThat(abort.getReason()).isEqualTo(AbortReason.LOW_BATTERY);
                    assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo(tracePrefix + "-" + (i + 1));
                    assertThat(message.getJMSCorrelationID()).isEqualTo("c020-correlation-" + (i + 1));
                    assertThat(message.getJMSDeliveryMode()).isEqualTo(DeliveryMode.PERSISTENT);
                    var expected = pickedUp ? OrderStatus.MANUAL_DELIVERY : OrderStatus.VALIDATED;
                    await().atMost(Duration.ofSeconds(15)).until(() -> orders.get(order).status() == expected);
                    send(session, abort, order); // omit broker duplicate ID to exercise saga UUID deduplication
                    verify(arbitration, timeout(5000).times(2)).onMissionAborted(argThat(e -> e.getEventId().equals(abort.getEventId())));
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_event WHERE event_id=?", Integer.class,
                            UUID.fromString(abort.getEventId()))).isEqualTo(1);
                    assertThat(orders.get(order).status()).isEqualTo(expected);
                    assertThat(stock.reserved(drugs.get(i))).isEqualTo(pickedUp ? 0 : 2);
                    assertThat(stock.available(drugs.get(i))).isEqualTo(8);
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_decision_outbox WHERE order_id=?", Integer.class, order)).isEqualTo(1);
                }
                clock.set(TimeUnit.SECONDS.toNanos(200)); fleetType.getMethod("tick", String.class).invoke(fleet, "R-01");
                // Consume intentional saga replay copies from the independent observation queue.
                for (int i = 0; i < commands.size(); i++) assertThat(aborts.receive(3000)).isNotNull();
                assertThat(aborts.receive(300)).isNull();
            } finally { fleetType.getMethod("close").invoke(fleet); }
        }
    }
    private void send(Session session, SpecificRecord event, UUID order) throws Exception {
        var message = messages.toMessage(session, event);
        message.setStringProperty(MessageHeaders.ORDER_ID, order.toString());
        message.setStringProperty(MessageHeaders.TRACE_ID, tracePrefix + "-input");
        try (var producer = session.createProducer(session.createTopic(Addresses.EVENTS))) {
            producer.send(message, DeliveryMode.PERSISTENT, 4, 0);
        }
    }
}
