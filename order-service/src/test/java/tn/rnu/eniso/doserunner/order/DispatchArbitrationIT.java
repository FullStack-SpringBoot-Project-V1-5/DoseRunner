package tn.rnu.eniso.doserunner.order;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.activemq.ArtemisContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.AbortReason;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.PickupConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.RobotAssigned;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.order.facade.DispatchArbitrationFacade;
import tn.rnu.eniso.doserunner.order.facade.DispatchDecisionPublicationFacade;
import tn.rnu.eniso.doserunner.order.facade.DispatchDecisionRelay;
import tn.rnu.eniso.doserunner.order.facade.OrderFacade;
import tn.rnu.eniso.doserunner.order.facade.OrderView;
import tn.rnu.eniso.doserunner.order.facade.PlaceOrderCommand;
import tn.rnu.eniso.doserunner.order.facade.SagaFacade;
import tn.rnu.eniso.doserunner.order.facade.SagaOutcome;
import tn.rnu.eniso.doserunner.order.messaging.DispatchDecisionPublisher;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventNotApplicableYetException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;
import tn.rnu.eniso.doserunner.order.support.TestStock;
import tn.rnu.eniso.doserunner.testsupport.TestJwtConfiguration;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

@SpringBootTest(classes = OrderServiceApplication.class, properties = {
        "doserunner.order.dispatch-timeout.relay-enabled=false",
        "doserunner.order.dispatch-decision.relay-enabled=false"})
@Import(TestJwtConfiguration.class)
class DispatchArbitrationIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ContainersSupport.newPostgres();

    @ServiceConnection
    static final ArtemisContainer ARTEMIS = ContainersSupport.newBrokerWithDeployedConfiguration();

    static {
        POSTGRES.start();
        ARTEMIS.start();
    }

    private static final int QTY = 2;
    private static final Duration SETTLE = Duration.ofSeconds(15);

    @Autowired
    private OrderFacade orderFacade;

    @Autowired
    private DispatchArbitrationFacade arbitration;

    @Autowired
    private SagaFacade sagaFacade;

    @Autowired
    private DispatchDecisionRelay relay;

    @Autowired
    private DispatchDecisionPublicationFacade publication;

    @Autowired
    private ConnectionFactory connectionFactory;

    @Autowired
    private AvroJmsMessages messages;

    @Autowired
    private AvroMessageCodec codec;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoSpyBean
    private DispatchDecisionPublisher publisher;

    private TestStock stock;
    private Connection connection;
    private Session session;

    @BeforeEach
    void connect() throws Exception {
        stock = new TestStock(jdbc);
        connection = connectionFactory.createConnection();
        session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
        connection.start();
        MDC.put(TraceHeaders.MDC_TRACE_ID, "arbitration-it");
    }

    @AfterEach
    void disconnect() throws Exception {
        MDC.clear();
        reset(publisher);
        connection.close();
        drainDecisions();
    }

    @Test
    void anAssignmentFromTheBrokerIsAcceptedAndALaterTimeoutChangesNothing() throws Exception {
        String drug = stock.newDrug(true, 10);
        UUID orderId = validatedOrder(drug);
        MessageConsumer decisionsOnTheBus = decisionsFor(orderId);
        RobotAssigned assigned = robotAssigned(orderId, "R-01", "M-" + orderId);

        publishAsDispatch(assigned, orderId);
        awaitStatus(orderId, OrderStatus.ASSIGNED);
        assertThat(relay.relayNext()).isTrue();

        Message message = decisionsOnTheBus.receive(SETTLE.toMillis());
        assertThat(message).isNotNull();
        DispatchDecision decision = messages.fromMessage(message, DispatchDecision.class);
        assertThat(decision.getOutcome()).isEqualTo(DispatchDecisionOutcome.ACCEPTED);
        assertThat(decision.getCausationEventId()).isEqualTo(assigned.getEventId());
        assertThat(decision.getMissionId()).isEqualTo(mission("M-" + orderId));
        assertThat(decision.getRobotId()).isEqualTo("R-01");
        assertThat(decision.getReason()).isNull();
        assertThat(message.getStringProperty(MessageHeaders.EVENT_TYPE)).isEqualTo("DispatchDecision");
        assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("dispatch-" + orderId);
        assertThat(message.getStringProperty(DispatchDecisionPublisher.DUPLICATE_ID_PROPERTY))
                .isEqualTo("order:dispatch-decision:" + decision.getEventId());

        assertThat(arbitration.onDispatchTimedOut(scheduledTimeout(orderId))).isEqualTo(SagaOutcome.IGNORED);
        assertThat(orderFacade.get(orderId).status()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(stock.reserved(drug)).isEqualTo(QTY);
        assertThat(decisionOutcomes(orderId)).containsExactly("ACCEPTED");
        assertThat(winner(orderId)).isEqualTo("ACCEPTED");
    }

    @Test
    void aTimeoutFirstReleasesTheStockOnceAndRejectsEveryLaterCandidate() {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        DispatchTimedOut timeout = scheduledTimeout(orderId);

        assertThat(arbitration.onDispatchTimedOut(timeout)).isEqualTo(SagaOutcome.APPLIED);
        assertThat(arbitration.onDispatchTimedOut(timeout)).isEqualTo(SagaOutcome.DUPLICATE);
        RobotAssigned late = robotAssigned(orderId, "R-02", "M-late-" + orderId);
        assertThat(arbitration.onRobotAssigned(late)).isEqualTo(SagaOutcome.IGNORED);

        OrderView order = orderFacade.get(orderId);
        assertThat(order.status()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(order.robotId()).isNull();
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(10);
        assertThat(winner(orderId)).isEqualTo("TIMED_OUT");

        DispatchDecision timedOut = storedDecision(timeout.getEventId());
        assertThat(timedOut.getOutcome()).isEqualTo(DispatchDecisionOutcome.TIMED_OUT);
        assertThat(timedOut.getMissionId()).isNull();
        assertThat(timedOut.getRobotId()).isNull();
        assertThat(timedOut.getReason()).isEqualTo("DISPATCH_TIMEOUT");
        DispatchDecision rejected = storedDecision(late.getEventId());
        assertThat(rejected.getOutcome()).isEqualTo(DispatchDecisionOutcome.REJECTED);
        assertThat(rejected.getMissionId()).isEqualTo(mission("M-late-" + orderId));
        assertThat(rejected.getRobotId()).isEqualTo("R-02");
        assertThat(rejected.getReason()).isEqualTo("DISPATCH_TIMEOUT");
    }

    @Test
    void anotherCandidateIsRejectedAndTheAcceptedCandidateReusesItsAcceptanceEvenAfterPickup() {
        UUID orderId = validatedOrder(stock.newDrug(false, 10));
        RobotAssigned first = robotAssigned(orderId, "R-03", "M-3-" + orderId);
        assertThat(arbitration.onRobotAssigned(first)).isEqualTo(SagaOutcome.APPLIED);
        UUID acceptance = decisionIdFor(first.getEventId());
        drainDecisions();
        assertThat(sentAt(acceptance)).isNotNull();

        RobotAssigned other = robotAssigned(orderId, "R-04", "M-4-" + orderId);
        assertThat(arbitration.onRobotAssigned(other)).isEqualTo(SagaOutcome.IGNORED);
        assertThat(storedDecision(other.getEventId()).getReason()).isEqualTo("OTHER_ASSIGNMENT_ACCEPTED");

        sagaFacade.onPickupConfirmed(PickupConfirmed.newBuilder().setEventId(UUID.randomUUID().toString())
                .setOccurredAt(now()).setOrderId(orderId.toString()).setRobotId("R-03").setPharmacistId("u-ph")
                .build());
        RobotAssigned replay = RobotAssigned.newBuilder(first).setEventId(UUID.randomUUID().toString()).build();
        assertThat(arbitration.onRobotAssigned(replay)).isEqualTo(SagaOutcome.IGNORED);

        assertThat(orderFacade.get(orderId).status()).isEqualTo(OrderStatus.PICKED_UP);
        assertThat(decisionOutcomes(orderId)).containsExactlyInAnyOrder("ACCEPTED", "REJECTED");
        assertThat(sentAt(acceptance)).as("the original acceptance is published again").isNull();
        assertThat(winner(orderId)).isEqualTo("ACCEPTED");
    }

    @Test
    void anExactDuplicateKeepsItsReplyAndAChangedPayloadUnderTheSameIdChangesNothing() {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        RobotAssigned assigned = robotAssigned(orderId, "R-05", "M-5-" + orderId);
        arbitration.onRobotAssigned(assigned);
        UUID acceptance = decisionIdFor(assigned.getEventId());
        drainDecisions();
        assertThat(sentAt(acceptance)).isNotNull();

        assertThat(arbitration.onRobotAssigned(assigned)).isEqualTo(SagaOutcome.DUPLICATE);
        assertThat(sentAt(acceptance)).isNull();
        RobotAssigned tampered = RobotAssigned.newBuilder(assigned).setMissionId(mission("M-other")).build();
        assertThatThrownBy(() -> arbitration.onRobotAssigned(tampered))
                .isInstanceOf(SagaEventRejectedException.class);

        OrderView order = orderFacade.get(orderId);
        assertThat(order.status()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(decisionOutcomes(orderId)).containsExactly("ACCEPTED");
        assertThat(processedEvents(orderId)).isEqualTo(1);
        assertThat(stock.reserved(drug)).isEqualTo(QTY);
    }

    @Test
    void onlyTheScheduledTimeoutCountsAndAnAssignmentBeforeValidationIsRetried() {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        DispatchTimedOut scheduled = scheduledTimeout(orderId);
        DispatchTimedOut freshId = DispatchTimedOut.newBuilder(scheduled)
                .setEventId(UUID.randomUUID().toString()).build();
        DispatchTimedOut earlier = DispatchTimedOut.newBuilder(scheduled)
                .setOccurredAt(scheduled.getOccurredAt().minusSeconds(1)).build();

        assertThatThrownBy(() -> arbitration.onDispatchTimedOut(freshId))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThatThrownBy(() -> arbitration.onDispatchTimedOut(earlier))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThat(orderFacade.get(orderId).status()).isEqualTo(OrderStatus.VALIDATED);
        assertThat(stock.reserved(drug)).isEqualTo(QTY);

        OrderView placed = orderFacade.place(new PlaceOrderCommand("P-ARB", drug, QTY, "CARDIO-2", "214"), "u-nurse");
        assertThatThrownBy(() -> arbitration.onRobotAssigned(robotAssigned(placed.id(), "R-06", "M-6")))
                .isInstanceOf(SagaEventNotApplicableYetException.class);
        assertThat(processedEvents(placed.id())).isZero();
        assertThat(decisionOutcomes(placed.id())).isEmpty();
    }

    @Test
    void aFailingDecisionWriteRollsBackStateStockInboxAndWinnerTogether() {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        DispatchTimedOut timeout = scheduledTimeout(orderId);
        jdbc.execute("CREATE FUNCTION arbitration_reject_decision() RETURNS trigger LANGUAGE plpgsql AS $$ "
                + "BEGIN RAISE EXCEPTION 'synthetic decision write failure'; END $$");
        jdbc.execute("CREATE TRIGGER arbitration_reject_decision BEFORE INSERT ON dispatch_decision_outbox "
                + "FOR EACH ROW EXECUTE FUNCTION arbitration_reject_decision()");
        try {
            assertThatThrownBy(() -> arbitration.onDispatchTimedOut(timeout))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        } finally {
            jdbc.execute("DROP TRIGGER arbitration_reject_decision ON dispatch_decision_outbox");
            jdbc.execute("DROP FUNCTION arbitration_reject_decision()");
        }

        assertThat(orderFacade.get(orderId).status()).isEqualTo(OrderStatus.VALIDATED);
        assertThat(stock.reserved(drug)).isEqualTo(QTY);
        assertThat(processedEvents(orderId)).isZero();
        assertThat(winner(orderId)).isNull();

        assertThat(arbitration.onDispatchTimedOut(timeout)).isEqualTo(SagaOutcome.APPLIED);
        assertThat(stock.reserved(drug)).isZero();
    }

    @Test
    void aBrokerFailureAndALostSentMarkerRepublishTheSameBytesUnderTheSameIdentity() throws Exception {
        UUID orderId = validatedOrder(stock.newDrug(false, 10));
        MessageConsumer decisionsOnTheBus = decisionsFor(orderId);
        RobotAssigned assigned = robotAssigned(orderId, "R-07", "M-7-" + orderId);
        arbitration.onRobotAssigned(assigned);
        UUID decisionId = decisionIdFor(assigned.getEventId());
        byte[] storedBytes = payloadOf(decisionId);

        try (ActiveMQConnectionFactory wrongCredentials = new ActiveMQConnectionFactory(ARTEMIS.getBrokerUrl(),
                "wrong-user", "wrong-password")) {
            DispatchDecisionPublisher failing = new DispatchDecisionPublisher(wrongCredentials);
            doAnswer(call -> {
                failing.publish(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3));
                return null;
            }).doCallRealMethod().when(publisher).publish(any(), any(), any(), anyString());
            assertThatThrownBy(relay::relayNext).isInstanceOf(org.springframework.jms.JmsException.class);
        }
        assertThat(sentAt(decisionId)).isNull();
        assertThat(decisionsOnTheBus.receive(300)).isNull();

        publication.publish(storedBytes, decisionId, orderId, "arbitration-it");
        assertThat(sentAt(decisionId)).as("the broker took it but the marker never committed").isNull();
        assertThat(relay.relayNext()).isTrue();
        assertThat(sentAt(decisionId)).isNotNull();

        Message first = decisionsOnTheBus.receive(SETTLE.toMillis());
        assertThat(first).isNotNull();
        assertThat(messages.fromMessage(first, DispatchDecision.class).getEventId()).isEqualTo(decisionId.toString());
        assertThat(decisionsOnTheBus.receive(1_000)).as("the broker drops the second copy by its duplicate id")
                .isNull();
    }

    @Test
    void assignmentAndTimeoutRacingOnTwoInstancesLeaveExactlyOneWinnerPerOrder() throws Exception {
        int orders = 12;
        String drug = stock.newDrug(false, orders * QTY);
        List<UUID> orderIds = new ArrayList<>();
        for (int i = 0; i < orders; i++) {
            orderIds.add(validatedOrder(drug));
        }
        try (ConfigurableApplicationContext secondInstance = startSecondInstance();
             ExecutorService pool = Executors.newFixedThreadPool(2)) {
            DispatchArbitrationFacade otherArbitration = secondInstance.getBean(DispatchArbitrationFacade.class);
            for (UUID orderId : orderIds) {
                CyclicBarrier start = new CyclicBarrier(2);
                DispatchTimedOut timeout = scheduledTimeout(orderId);
                RobotAssigned assigned = robotAssigned(orderId, "R-08", "M-8-" + orderId);
                Future<SagaOutcome> timedOut = pool.submit(() -> {
                    start.await();
                    return arbitration.onDispatchTimedOut(timeout);
                });
                Future<SagaOutcome> accepted = pool.submit(() -> {
                    start.await();
                    return otherArbitration.onRobotAssigned(assigned);
                });
                assertThat(List.of(timedOut.get(), accepted.get())).doesNotContain(SagaOutcome.DUPLICATE);
            }
            assertThat(otherArbitration).isNotSameAs(arbitration);
        }

        int acceptedOrders = 0;
        for (UUID orderId : orderIds) {
            String winner = winner(orderId);
            OrderView order = orderFacade.get(orderId);
            if ("ACCEPTED".equals(winner)) {
                acceptedOrders++;
                assertThat(order.status()).isEqualTo(OrderStatus.ASSIGNED);
                assertThat(decisionOutcomes(orderId)).containsExactly("ACCEPTED");
            } else {
                assertThat(winner).isEqualTo("TIMED_OUT");
                assertThat(order.status()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
                assertThat(decisionOutcomes(orderId)).containsExactlyInAnyOrder("TIMED_OUT", "REJECTED");
            }
        }
        assertThat(stock.reserved(drug)).isEqualTo(acceptedOrders * QTY);
        assertThat(stock.available(drug)).isEqualTo((orders - acceptedOrders) * QTY);
    }

    @Test
    void aFreshReplayOfTheAcceptedMissionWithOtherContentChangesNothingAndAnEquivalentOneReusesTheAcceptance() {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        RobotAssigned accepted = robotAssigned(orderId, "R-11", "M-11-" + orderId);
        arbitration.onRobotAssigned(accepted);
        UUID acceptance = decisionIdFor(accepted.getEventId());
        drainDecisions();
        byte[] acceptedBytes = payloadOf(acceptance);
        Map<String, Object> winnerBefore = raceRow(orderId);

        List<RobotAssigned> conflicting = List.of(
                freshCopy(accepted).setEtaSeconds(accepted.getEtaSeconds() + 1).build(),
                freshCopy(accepted).setPath(List.of(new GridPoint(0, 0), new GridPoint(1, 1))).build(),
                freshCopy(accepted).setRobotId("R-99").build(),
                freshCopy(accepted).setOccurredAt(accepted.getOccurredAt().plusSeconds(1)).build());
        for (RobotAssigned replay : conflicting) {
            assertThatThrownBy(() -> arbitration.onRobotAssigned(replay))
                    .isInstanceOf(SagaEventRejectedException.class);
        }

        OrderView order = orderFacade.get(orderId);
        assertThat(order.status()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(order.robotId()).isEqualTo("R-11");
        assertThat(order.etaSeconds()).isEqualTo(accepted.getEtaSeconds());
        assertThat(stock.reserved(drug)).isEqualTo(QTY);
        assertThat(raceRow(orderId)).usingRecursiveComparison().isEqualTo(winnerBefore);
        assertThat(payloadOf(acceptance)).isEqualTo(acceptedBytes);
        assertThat(sentAt(acceptance)).as("a conflicting replay never re-arms the acceptance").isNotNull();
        assertThat(decisionOutcomes(orderId)).containsExactly("ACCEPTED");
        assertThat(processedEvents(orderId)).isEqualTo(1);

        assertThat(arbitration.onRobotAssigned(freshCopy(accepted).build())).isEqualTo(SagaOutcome.IGNORED);
        assertThat(sentAt(acceptance)).as("an equivalent replay re-sends the original acceptance").isNull();
        assertThat(payloadOf(acceptance)).isEqualTo(acceptedBytes);
        assertThat(decisionOutcomes(orderId)).containsExactly("ACCEPTED");
        assertThat(stock.reserved(drug)).isEqualTo(QTY);
    }

    @Test
    void dispatchMessagesWhoseHeadersDoNotMatchTheirBodyEndInTheDeadLetterQueueWithoutEffects() throws Exception {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        UUID otherOrder = validatedOrder(drug);
        MessageConsumer deadLetters = session.createConsumer(session.createQueue(Addresses.DLQ),
                "bindingCase LIKE 'binding-%'");
        RobotAssigned assigned = robotAssigned(orderId, "R-12", "M-12-" + orderId);

        sendRaw(assigned, "binding-other-order", "RobotAssigned", otherOrder.toString());
        sendRaw(assigned, "binding-wrong-type", "DispatchTimedOut", orderId.toString());
        sendRaw(assigned, "binding-no-order", "RobotAssigned", null);
        sendRaw(scheduledTimeout(orderId), "binding-timeout-other-order", "DispatchTimedOut", otherOrder.toString());

        List<String> dead = new ArrayList<>();
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        while (dead.size() < 4 && Instant.now().isBefore(deadline)) {
            Message message = deadLetters.receive(1_000);
            if (message != null) {
                dead.add(message.getStringProperty("bindingCase"));
            }
        }
        assertThat(dead).containsExactlyInAnyOrder("binding-other-order", "binding-wrong-type", "binding-no-order",
                "binding-timeout-other-order");
        for (UUID untouched : List.of(orderId, otherOrder)) {
            assertThat(orderFacade.get(untouched).status()).isEqualTo(OrderStatus.VALIDATED);
            assertThat(processedEvents(untouched)).isZero();
            assertThat(decisionOutcomes(untouched)).isEmpty();
            assertThat(winner(untouched)).isNull();
        }
        assertThat(stock.reserved(drug)).isEqualTo(2 * QTY);
    }

    @Test
    void aBrokenDownMissionIsReplacedTwiceThenManualDeliveryReleasesTheStockOnce() throws Exception {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        RobotAssigned first = robotAssigned(orderId, "R-01", "C021-A-" + orderId);
        arbitration.onRobotAssigned(first);
        byte[] firstAcceptance = payloadOf(decisionIdFor(first.getEventId()));

        publishAsRobot(missionAborted(first, AbortReason.LOW_BATTERY), orderId);
        awaitStatus(orderId, OrderStatus.VALIDATED);
        assertThat(timeoutAttempts(orderId)).containsExactly(0, 1);
        assertThat(arbitration.onDispatchTimedOut(scheduledTimeout(orderId, 0))).isEqualTo(SagaOutcome.IGNORED);
        assertThat(orderFacade.get(orderId).status()).isEqualTo(OrderStatus.VALIDATED);

        RobotAssigned second = robotAssigned(orderId, "R-02", "C021-B-" + orderId);
        RobotAssigned concurrent = robotAssigned(orderId, "R-03", "C021-C-" + orderId);
        assertThat(arbitration.onRobotAssigned(second)).isEqualTo(SagaOutcome.APPLIED);
        assertThat(arbitration.onRobotAssigned(concurrent)).isEqualTo(SagaOutcome.IGNORED);
        assertThat(storedDecision(concurrent.getEventId()).getReason()).isEqualTo("OTHER_ASSIGNMENT_ACCEPTED");

        MissionAborted secondAbort = missionAborted(second, AbortReason.ROBOT_FAULT);
        assertThat(arbitration.onMissionAborted(secondAbort)).isEqualTo(SagaOutcome.APPLIED);
        assertThat(arbitration.onMissionAborted(secondAbort)).isEqualTo(SagaOutcome.DUPLICATE);
        assertThat(arbitration.onMissionAborted(missionAborted(first, AbortReason.LOW_BATTERY)))
                .isEqualTo(SagaOutcome.IGNORED);
        assertThat(timeoutAttempts(orderId)).containsExactly(0, 1, 2);

        RobotAssigned third = robotAssigned(orderId, "R-01", "C021-D-" + orderId);
        arbitration.onRobotAssigned(third);
        assertThat(orderFacade.get(orderId).robotId()).isEqualTo("R-01");
        assertThatThrownBy(() -> arbitration.onRobotAssigned(freshCopy(first).build()))
                .isInstanceOf(SagaEventRejectedException.class);
        assertThat(stock.reserved(drug)).isEqualTo(QTY);

        arbitration.onMissionAborted(missionAborted(third, AbortReason.PATH_BLOCKED));
        OrderView manual = orderFacade.get(orderId);
        assertThat(manual.status()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(manual.manualDeliveryReason()).isEqualTo("MISSION_ABORTED_PATH_BLOCKED");
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(10);
        assertThat(timeoutAttempts(orderId)).containsExactly(0, 1, 2);

        RobotAssigned late = robotAssigned(orderId, "R-02", "C021-E-" + orderId);
        arbitration.onRobotAssigned(late);
        assertThat(storedDecision(late.getEventId()).getReason()).isEqualTo("REPLACEMENT_LIMIT_REACHED");
        assertThat(arbitration.onDispatchTimedOut(scheduledTimeout(orderId, 2))).isEqualTo(SagaOutcome.IGNORED);

        assertThat(stock.available(drug)).isEqualTo(10);
        assertThat(decisionOutcomes(orderId)).containsExactlyInAnyOrder("ACCEPTED", "ACCEPTED", "REJECTED", "ACCEPTED",
                "REJECTED");
        assertThat(jdbc.queryForList("SELECT attempt || ':' || outcome || ':' || (aborted_at IS NOT NULL) "
                + "FROM dispatch_race WHERE order_id = ? ORDER BY attempt", String.class, orderId))
                .containsExactly("0:ACCEPTED:true", "1:ACCEPTED:true", "2:ACCEPTED:true");
        assertThat(payloadOf(decisionIdFor(first.getEventId()))).isEqualTo(firstAcceptance);
        drainDecisions();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_decision_outbox WHERE order_id = ? "
                + "AND sent_at IS NULL", Integer.class, orderId)).isZero();
    }

    @Test
    void theReplacementTimeoutWinsWhenNoReplacementIsAcceptedInTime() {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        RobotAssigned first = robotAssigned(orderId, "R-01", "C021-T-" + orderId);
        arbitration.onRobotAssigned(first);
        arbitration.onMissionAborted(missionAborted(first, AbortReason.ROBOT_FAULT));

        DispatchTimedOut replacementTimeout = scheduledTimeout(orderId, 1);
        assertThat(replacementTimeout.getOccurredAt()).isAfter(scheduledTimeout(orderId, 0).getOccurredAt());
        assertThat(arbitration.onDispatchTimedOut(replacementTimeout)).isEqualTo(SagaOutcome.APPLIED);

        OrderView manual = orderFacade.get(orderId);
        assertThat(manual.status()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(manual.manualDeliveryReason()).isEqualTo("DISPATCH_TIMEOUT");
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(10);
        DispatchDecision timedOut = storedDecision(replacementTimeout.getEventId());
        assertThat(timedOut.getOutcome()).isEqualTo(DispatchDecisionOutcome.TIMED_OUT);
        assertThat(timedOut.getMissionId()).isNull();

        RobotAssigned tooLate = robotAssigned(orderId, "R-02", "C021-U-" + orderId);
        arbitration.onRobotAssigned(tooLate);
        assertThat(storedDecision(tooLate.getEventId()).getReason()).isEqualTo("DISPATCH_TIMEOUT");
        assertThat(arbitration.onDispatchTimedOut(replacementTimeout)).isEqualTo(SagaOutcome.DUPLICATE);
        assertThat(stock.available(drug)).isEqualTo(10);
        assertThat(jdbc.queryForList("SELECT attempt || ':' || outcome FROM dispatch_race WHERE order_id = ? "
                + "ORDER BY attempt", String.class, orderId)).containsExactly("0:ACCEPTED", "1:TIMED_OUT");
    }

    @Test
    void aReplacementProposedBeforeTheAbortIsRejectedThenAcceptedWhenDispatchProposesItAgainAfterTheAbort() {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        RobotAssigned first = robotAssigned(orderId, "R-01", "C021-E-" + orderId);
        arbitration.onRobotAssigned(first);
        RobotAssigned early = robotAssigned(orderId, "R-02", "C021-F-" + orderId);

        arbitration.onRobotAssigned(early);
        assertThat(storedDecision(early.getEventId()).getReason()).isEqualTo("OTHER_ASSIGNMENT_ACCEPTED");
        arbitration.onMissionAborted(missionAborted(first, AbortReason.LOW_BATTERY));
        RobotAssigned proposedAgain = freshCopy(early).setOccurredAt(now()).build();
        arbitration.onRobotAssigned(proposedAgain);

        assertThat(storedDecision(proposedAgain.getEventId()).getOutcome()).isEqualTo(DispatchDecisionOutcome.ACCEPTED);
        assertThat(storedDecision(proposedAgain.getEventId()).getMissionId()).isEqualTo(early.getMissionId());
        assertThat(orderFacade.get(orderId).status()).isEqualTo(OrderStatus.ASSIGNED);
        assertThat(orderFacade.get(orderId).robotId()).isEqualTo("R-02");
        assertThat(stock.reserved(drug)).isEqualTo(QTY);
        assertThat(arbitration.onRobotAssigned(early)).isEqualTo(SagaOutcome.DUPLICATE);
        assertThat(storedDecision(early.getEventId()).getReason()).isEqualTo("OTHER_ASSIGNMENT_ACCEPTED");
        assertThat(jdbc.queryForList("SELECT attempt || ':' || outcome FROM dispatch_race WHERE order_id = ? "
                + "ORDER BY attempt", String.class, orderId)).containsExactly("0:ACCEPTED", "1:ACCEPTED");
    }

    @Test
    void anOperatorCancelGoesToManualDeliveryWithoutOpeningAReplacement() {
        String drug = stock.newDrug(false, 10);
        UUID orderId = validatedOrder(drug);
        RobotAssigned first = robotAssigned(orderId, "R-01", "C021-O-" + orderId);
        arbitration.onRobotAssigned(first);

        arbitration.onMissionAborted(missionAborted(first, AbortReason.OPERATOR_CANCEL));

        assertThat(orderFacade.get(orderId).status()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
        assertThat(stock.available(drug)).isEqualTo(10);
        assertThat(timeoutAttempts(orderId)).containsExactly(0);
        RobotAssigned candidate = robotAssigned(orderId, "R-02", "C021-P-" + orderId);
        arbitration.onRobotAssigned(candidate);
        assertThat(storedDecision(candidate.getEventId()).getReason()).isEqualTo("ORDER_NOT_DISPATCHABLE");
    }

    @Test
    void replacementCandidatesAndTheReplacementTimeoutRacingOnTwoInstancesLeaveOneWinnerPerAttempt()
            throws Exception {
        int orders = 8;
        String drug = stock.newDrug(false, orders * QTY);
        List<UUID> orderIds = new ArrayList<>();
        for (int i = 0; i < orders; i++) {
            UUID orderId = validatedOrder(drug);
            RobotAssigned first = robotAssigned(orderId, "R-01", "C021-R-" + orderId);
            arbitration.onRobotAssigned(first);
            arbitration.onMissionAborted(missionAborted(first, AbortReason.LOW_BATTERY));
            orderIds.add(orderId);
        }
        try (ConfigurableApplicationContext secondInstance = startSecondInstance();
             ExecutorService pool = Executors.newFixedThreadPool(3)) {
            DispatchArbitrationFacade otherArbitration = secondInstance.getBean(DispatchArbitrationFacade.class);
            for (UUID orderId : orderIds) {
                CyclicBarrier start = new CyclicBarrier(3);
                DispatchTimedOut timeout = scheduledTimeout(orderId, 1);
                RobotAssigned onThisInstance = robotAssigned(orderId, "R-02", "C021-S-" + orderId);
                RobotAssigned onTheOther = robotAssigned(orderId, "R-03", "C021-V-" + orderId);
                List<Future<SagaOutcome>> outcomes = List.of(
                        pool.submit(() -> {
                            start.await();
                            return arbitration.onDispatchTimedOut(timeout);
                        }),
                        pool.submit(() -> {
                            start.await();
                            return arbitration.onRobotAssigned(onThisInstance);
                        }),
                        pool.submit(() -> {
                            start.await();
                            return otherArbitration.onRobotAssigned(onTheOther);
                        }));
                for (Future<SagaOutcome> outcome : outcomes) {
                    assertThat(outcome.get()).isNotEqualTo(SagaOutcome.DUPLICATE);
                }
            }
        }

        int replaced = 0;
        for (UUID orderId : orderIds) {
            List<String> winners = jdbc.queryForList(
                    "SELECT outcome FROM dispatch_race WHERE order_id = ? AND attempt = 1", String.class, orderId);
            assertThat(winners).hasSize(1);
            OrderView order = orderFacade.get(orderId);
            if ("ACCEPTED".equals(winners.getFirst())) {
                replaced++;
                assertThat(order.status()).isEqualTo(OrderStatus.ASSIGNED);
                assertThat(decisionOutcomes(orderId)).containsExactlyInAnyOrder("ACCEPTED", "ACCEPTED", "REJECTED");
            } else {
                assertThat(order.status()).isEqualTo(OrderStatus.MANUAL_DELIVERY);
                assertThat(decisionOutcomes(orderId)).containsExactlyInAnyOrder("ACCEPTED", "TIMED_OUT", "REJECTED",
                        "REJECTED");
            }
        }
        assertThat(stock.reserved(drug)).isEqualTo(replaced * QTY);
        assertThat(stock.available(drug)).isEqualTo((orders - replaced) * QTY);
    }

    private ConfigurableApplicationContext startSecondInstance() {
        return new SpringApplicationBuilder(OrderServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run("--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.artemis.broker-url=" + ARTEMIS.getBrokerUrl(),
                        "--spring.artemis.user=" + ARTEMIS.getUser(),
                        "--spring.artemis.password=" + ARTEMIS.getPassword(),
                        "--doserunner.order.saga.listener-enabled=false",
                        "--doserunner.order.dispatch-timeout.relay-enabled=false",
                        "--doserunner.order.dispatch-decision.relay-enabled=false");
    }

    private void sendRaw(org.apache.avro.specific.SpecificRecord event, String bindingCase, String eventType,
                         String orderIdHeader) throws Exception {
        MessageProducer producer = session.createProducer(session.createTopic(Addresses.EVENTS));
        Message message = messages.toMessage(session, event);
        message.setStringProperty(MessageHeaders.EVENT_TYPE, eventType);
        if (orderIdHeader != null) {
            message.setStringProperty(MessageHeaders.ORDER_ID, orderIdHeader);
        }
        message.setStringProperty(MessageHeaders.TRACE_ID, bindingCase);
        message.setStringProperty("bindingCase", bindingCase);
        producer.send(message);
    }

    private static RobotAssigned.Builder freshCopy(RobotAssigned original) {
        return RobotAssigned.newBuilder(original).setEventId(UUID.randomUUID().toString());
    }

    private Map<String, Object> raceRow(UUID orderId) {
        return jdbc.queryForMap("SELECT * FROM dispatch_race WHERE order_id = ?", orderId);
    }

    private int drainDecisions() {
        int published = 0;
        while (relay.relayNext()) {
            published++;
        }
        return published;
    }

    private UUID validatedOrder(String drug) {
        OrderView placed = orderFacade.place(new PlaceOrderCommand("P-ARB", drug, QTY, "CARDIO-2", "214"), "u-nurse");
        orderFacade.validate(placed.id(), "u-pharma");
        return placed.id();
    }

    private DispatchTimedOut scheduledTimeout(UUID orderId) {
        return scheduledTimeout(orderId, 0);
    }

    private DispatchTimedOut scheduledTimeout(UUID orderId, int attempt) {
        return jdbc.queryForObject("SELECT event_id, deadline FROM dispatch_timeout_outbox "
                        + "WHERE order_id = ? AND attempt = ?",
                (row, index) -> DispatchTimedOut.newBuilder()
                        .setEventId(row.getObject("event_id", UUID.class).toString())
                        .setOccurredAt(row.getTimestamp("deadline").toInstant())
                        .setOrderId(orderId.toString()).build(), orderId, attempt);
    }

    private List<Integer> timeoutAttempts(UUID orderId) {
        return jdbc.queryForList("SELECT attempt FROM dispatch_timeout_outbox WHERE order_id = ? ORDER BY attempt",
                Integer.class, orderId);
    }

    private void publishAsRobot(MissionAborted event, UUID orderId) throws Exception {
        MessageProducer producer = session.createProducer(session.createTopic(Addresses.EVENTS));
        Message message = messages.toMessage(session, event);
        message.setStringProperty(MessageHeaders.ORDER_ID, orderId.toString());
        message.setStringProperty(MessageHeaders.TRACE_ID, "robot-" + orderId);
        producer.send(message);
    }

    private static MissionAborted missionAborted(RobotAssigned accepted, AbortReason reason) {
        return MissionAborted.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(now())
                .setOrderId(accepted.getOrderId()).setRobotId(accepted.getRobotId())
                .setMissionId(accepted.getMissionId()).setReason(reason).build();
    }

    private void publishAsDispatch(RobotAssigned event, UUID orderId) throws Exception {
        MessageProducer producer = session.createProducer(session.createTopic(Addresses.EVENTS));
        Message message = messages.toMessage(session, event);
        message.setStringProperty(MessageHeaders.ORDER_ID, orderId.toString());
        message.setStringProperty(MessageHeaders.TRACE_ID, "dispatch-" + orderId);
        producer.send(message);
    }

    private MessageConsumer decisionsFor(UUID orderId) throws Exception {
        return session.createConsumer(session.createTopic(Addresses.EVENTS), MessageHeaders.ORDER_ID + " = '"
                + orderId + "' AND " + MessageHeaders.EVENT_TYPE + " = 'DispatchDecision'");
    }

    private void awaitStatus(UUID orderId, OrderStatus expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(SETTLE);
        while (orderFacade.get(orderId).status() != expected && Instant.now().isBefore(deadline)) {
            Thread.sleep(100);
        }
        assertThat(orderFacade.get(orderId).status()).isEqualTo(expected);
    }

    private DispatchDecision storedDecision(String causationEventId) {
        return codec.decode(jdbc.queryForObject(
                "SELECT payload FROM dispatch_decision_outbox WHERE causation_event_id = ?::uuid", byte[].class,
                causationEventId), DispatchDecision.class);
    }

    private UUID decisionIdFor(String causationEventId) {
        return jdbc.queryForObject("SELECT event_id FROM dispatch_decision_outbox WHERE causation_event_id = ?::uuid",
                UUID.class, causationEventId);
    }

    private byte[] payloadOf(UUID decisionId) {
        return jdbc.queryForObject("SELECT payload FROM dispatch_decision_outbox WHERE event_id = ?", byte[].class,
                decisionId);
    }

    private Object sentAt(UUID decisionId) {
        return jdbc.queryForObject("SELECT sent_at FROM dispatch_decision_outbox WHERE event_id = ?", Object.class,
                decisionId);
    }

    private List<String> decisionOutcomes(UUID orderId) {
        return jdbc.queryForList("SELECT outcome FROM dispatch_decision_outbox WHERE order_id = ?", String.class,
                orderId);
    }

    private String winner(UUID orderId) {
        return jdbc.query("SELECT outcome FROM dispatch_race WHERE order_id = ?", (row, index) -> row.getString(1),
                orderId).stream().findFirst().orElse(null);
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

    private static String mission(String label) {
        return UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
