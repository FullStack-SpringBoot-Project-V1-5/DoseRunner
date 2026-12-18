package tn.rnu.eniso.doserunner.order;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.AbortReason;
import tn.rnu.eniso.doserunner.contracts.events.DeliveryConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.PickupConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.RobotAssigned;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.order.facade.OrderFacade;
import tn.rnu.eniso.doserunner.order.facade.OrderView;
import tn.rnu.eniso.doserunner.order.facade.PlaceOrderCommand;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;
import tn.rnu.eniso.doserunner.order.support.TestStock;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OrderSagaIT extends ContainersSupport {

    private static final Duration SETTLE_TIMEOUT = Duration.ofSeconds(15);
    private static final int QTY = 2;

    @Autowired
    private OrderFacade orderFacade;

    @Autowired
    private ConnectionFactory connectionFactory;

    @Autowired
    private AvroJmsMessages messages;

    @Autowired
    private JdbcTemplate jdbc;

    private TestStock stock;
    private Connection connection;
    private Session session;
    private MessageProducer eventsProducer;

    @BeforeEach
    void connectAsDispatchAndRobot() throws Exception {
        stock = new TestStock(jdbc);
        connection = connectionFactory.createConnection();
        session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
        eventsProducer = session.createProducer(session.createTopic(Addresses.EVENTS));
        connection.start();
    }

    @AfterEach
    void disconnect() throws Exception {
        connection.close();
    }

    @Test
    void happyPathMovesTheOrderToDeliveredAndHandsTheStockOver() throws Exception {
        String drug = stock.newDrug(true, 10);
        UUID orderId = validatedOrder(drug);

        publish(robotAssigned(orderId, "R-01", "M-" + orderId), orderId);
        OrderView assigned = awaitStatus(orderId, OrderStatus.ASSIGNED);
        assertThat(assigned.robotId()).isEqualTo("R-01");
        assertThat(assigned.etaSeconds()).isEqualTo(42);

        publish(pickupConfirmed(orderId, "R-01"), orderId);
        awaitStatus(orderId, OrderStatus.PICKED_UP);
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(10 - QTY);

        publish(deliveryConfirmed(orderId, "R-01", "u-nurse-saga"), orderId);
        OrderView delivered = awaitStatus(orderId, OrderStatus.DELIVERED);
        assertThat(delivered.deliveredTo()).isEqualTo("u-nurse-saga");
        assertThat(processedEvents(orderId)).isEqualTo(3);
    }

    @Test
    void duplicateEventsChangeNothing() throws Exception {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        RobotAssigned assigned = robotAssigned(orderId, "R-02", "M-" + orderId);
        PickupConfirmed pickup = pickupConfirmed(orderId, "R-02");

        publish(assigned, orderId);
        publish(assigned, orderId);
        publish(pickup, orderId);
        publish(pickup, orderId);
        awaitStatus(orderId, OrderStatus.PICKED_UP);
        publish(deliveryConfirmed(orderId, "R-02", "u-nurse"), orderId);
        awaitStatus(orderId, OrderStatus.DELIVERED);

        assertThat(processedEvents(orderId)).isEqualTo(3);
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(10 - QTY);
    }

    @Test
    void dispatchTimeoutWithoutAssignmentReleasesTheStockForManualDelivery() throws Exception {
        String drug = stock.newDrug(true, 10);
        UUID orderId = validatedOrder(drug);
        assertThat(stock.reserved(drug)).isEqualTo(QTY);

        publish(dispatchTimedOut(orderId), orderId);

        OrderView manual = awaitStatus(orderId, OrderStatus.MANUAL_DELIVERY);
        assertThat(manual.manualDeliveryReason()).isEqualTo("DISPATCH_TIMEOUT");
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(10);
    }

    @Test
    void dispatchTimeoutAfterAssignmentIsIgnored() throws Exception {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        publish(robotAssigned(orderId, "R-03", "M-" + orderId), orderId);
        awaitStatus(orderId, OrderStatus.ASSIGNED);

        publish(dispatchTimedOut(orderId), orderId);
        awaitProcessedEvents(orderId, 2);

        assertThat(orderFacade.get(orderId).status()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(stock.reserved(drug)).isEqualTo(QTY);
    }

    @Test
    void anAbortBeforePickupRequeuesAndTheReplacementMissionIsAccepted() throws Exception {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        publish(robotAssigned(orderId, "R-01", "M-1-" + orderId), orderId);
        awaitStatus(orderId, OrderStatus.ASSIGNED);

        publish(missionAborted(orderId, "R-01", "M-1-" + orderId, AbortReason.ROBOT_FAULT), orderId);
        OrderView requeued = awaitStatus(orderId, OrderStatus.VALIDATED);
        assertThat(requeued.robotId()).isNull();
        assertThat(jdbc.queryForList("SELECT attempt FROM dispatch_timeout_outbox WHERE order_id = ? ORDER BY attempt",
                Integer.class, orderId)).containsExactly(0, 1);

        publish(robotAssigned(orderId, "R-02", "M-2-" + orderId), orderId);
        OrderView replaced = awaitStatus(orderId, OrderStatus.ASSIGNED);
        assertThat(replaced.robotId()).isEqualTo("R-02");
        assertThat(jdbc.queryForList("SELECT outcome FROM dispatch_decision_outbox WHERE order_id = ?", String.class,
                orderId)).containsExactly("ACCEPTED", "ACCEPTED");
        assertThat(stock.reserved(drug)).isEqualTo(QTY);
    }

    @Test
    void anAbortAfterPickupNeedsManualDeliveryAndKeepsTheStockConsumed() throws Exception {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        publish(robotAssigned(orderId, "R-02", "M-2-" + orderId), orderId);
        awaitStatus(orderId, OrderStatus.ASSIGNED);
        publish(pickupConfirmed(orderId, "R-02"), orderId);
        awaitStatus(orderId, OrderStatus.PICKED_UP);

        publish(missionAborted(orderId, "R-02", "M-2-" + orderId, AbortReason.PATH_BLOCKED), orderId);

        OrderView manual = awaitStatus(orderId, OrderStatus.MANUAL_DELIVERY);
        assertThat(manual.manualDeliveryReason()).isEqualTo("MISSION_ABORTED_PATH_BLOCKED");
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(10 - QTY);
    }

    @Test
    void aPickupArrivingBeforeItsAssignmentIsAppliedOnRedelivery() throws Exception {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);

        publish(pickupConfirmed(orderId, "R-04"), orderId);
        publish(robotAssigned(orderId, "R-04", "M-" + orderId), orderId);

        awaitStatus(orderId, OrderStatus.PICKED_UP);
        assertThat(processedEvents(orderId)).isEqualTo(2);
    }

    @Test
    void anEventForAnUnknownOrderEndsInTheDeadLetterQueue() throws Exception {
        UUID unknownOrder = UUID.randomUUID();
        MessageConsumer deadLetters = session.createConsumer(session.createQueue(Addresses.DLQ),
                MessageHeaders.ORDER_ID + " = '" + unknownOrder + "'");

        publish(pickupConfirmed(unknownOrder, "R-01"), unknownOrder);

        Message dead = deadLetters.receive(SETTLE_TIMEOUT.toMillis());
        assertThat(dead).isNotNull();
        assertThat(dead.getStringProperty(MessageHeaders.EVENT_TYPE)).isEqualTo("PickupConfirmed");
        assertThat(processedEvents(unknownOrder)).isZero();
    }

    private UUID validatedOrder(String drug) {
        OrderView placed = orderFacade.place(new PlaceOrderCommand("P-SAGA", drug, QTY, "CARDIO-2", "214"),
                "u-nurse");
        orderFacade.validate(placed.id(), "u-pharma");
        return placed.id();
    }

    private void publish(SpecificRecord event, UUID orderId) throws Exception {
        Message message = messages.toMessage(session, event);
        message.setStringProperty(MessageHeaders.ORDER_ID, orderId.toString());
        message.setStringProperty(MessageHeaders.TRACE_ID, "saga-it-" + orderId);
        eventsProducer.send(message);
    }

    private OrderView awaitStatus(UUID orderId, OrderStatus expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(SETTLE_TIMEOUT);
        OrderView current = orderFacade.get(orderId);
        while (current.status() != expected && Instant.now().isBefore(deadline)) {
            Thread.sleep(100);
            current = orderFacade.get(orderId);
        }
        assertThat(current.status()).as("status of order %s", orderId).isEqualTo(expected);
        return current;
    }

    private void awaitProcessedEvents(UUID orderId, int expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(SETTLE_TIMEOUT);
        while (processedEvents(orderId) < expected && Instant.now().isBefore(deadline)) {
            Thread.sleep(100);
        }
        assertThat(processedEvents(orderId)).isEqualTo(expected);
    }

    private int processedEvents(UUID orderId) {
        return jdbc.queryForObject("SELECT count(*) FROM processed_event WHERE order_id = ?", Integer.class, orderId);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    private static RobotAssigned robotAssigned(UUID orderId, String robotId, String missionId) {
        return RobotAssigned.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(now())
                .setOrderId(orderId.toString()).setRobotId(robotId).setMissionId(mission(missionId)).setEtaSeconds(42)
                .setPath(List.of(new GridPoint(0, 0), new GridPoint(12, 3))).build();
    }

    private static PickupConfirmed pickupConfirmed(UUID orderId, String robotId) {
        return PickupConfirmed.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(now())
                .setOrderId(orderId.toString()).setRobotId(robotId).setPharmacistId("u-pharma").build();
    }

    private static DeliveryConfirmed deliveryConfirmed(UUID orderId, String robotId, String nurseId) {
        return DeliveryConfirmed.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(now())
                .setOrderId(orderId.toString()).setRobotId(robotId).setNurseId(nurseId).build();
    }

    private static MissionAborted missionAborted(UUID orderId, String robotId, String missionId, AbortReason reason) {
        return MissionAborted.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(now())
                .setOrderId(orderId.toString()).setRobotId(robotId).setMissionId(mission(missionId)).setReason(reason)
                .setDetail(null).build();
    }

    private DispatchTimedOut dispatchTimedOut(UUID orderId) {
        return jdbc.queryForObject("SELECT event_id, deadline FROM dispatch_timeout_outbox WHERE order_id = ?",
                (row, index) -> DispatchTimedOut.newBuilder()
                        .setEventId(row.getObject("event_id", UUID.class).toString())
                        .setOccurredAt(row.getTimestamp("deadline").toInstant())
                        .setOrderId(orderId.toString()).build(), orderId);
    }

    private static String mission(String label) {
        return UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
