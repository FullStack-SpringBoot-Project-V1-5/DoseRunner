package tn.rnu.eniso.doserunner.robotsim;

import jakarta.jms.*;
import java.lang.IllegalStateException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jms.core.*;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.robotsim.facade.SimulationFleet;
import tn.rnu.eniso.doserunner.robotsim.messaging.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MissionAbortedPublicationTest {
    final AtomicLong time = new AtomicLong();
    final JmsTemplate template = mock(JmsTemplate.class);
    final AvroMessageCodec codec = AvroMessageCodec.forContracts();
    final MissionAbortedPublisher abortPublisher = spy(new MissionAbortedPublisher(template, codec));
    final TelemetryPublisher telemetry = mock(TelemetryPublisher.class);
    final SimulationFleet fleet = new SimulationFleet(telemetry, abortPublisher, time::get, 0, 0, false);

    void tick(long second) { time.set(TimeUnit.SECONDS.toNanos(second)); fleet.tick("R-01"); }
    void precondition() {
        precondition(fleet);
    }
    void precondition(SimulationFleet target) {
        target.accept(SimulationFleetTest.command("R-01", 1, RobotBreakdownTest.route(97)), "active", "active-correlation");
        target.accept(SimulationFleetTest.command("R-01", 2, new GridPoint(0, 1)), "waiting", "waiting-correlation");
        for (int i = 1; i <= 95; i++) {
            time.set(TimeUnit.SECONDS.toNanos(i)); target.tick("R-01");
        }
        verifyNoInteractions(template);
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void shutdownDuringActiveAbortDoesNotStartWaitingSend(boolean restoreInterrupt) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
            catch (InterruptedException error) {
                if (restoreInterrupt) Thread.currentThread().interrupt();
                throw new IllegalStateException("shutdown interrupted active abort", error);
            }
            return null;
        }).when(abortPublisher).publish(any());
        var scheduled = new SimulationFleet(telemetry, abortPublisher, time::get, 0, 0, true);
        try (var closer = Executors.newSingleThreadExecutor()) {
            precondition(scheduled);
            time.set(TimeUnit.SECONDS.toNanos(96)); scheduled.start();
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            closer.submit(scheduled::close).get(3, TimeUnit.SECONDS);
            verify(abortPublisher, times(1)).publish(any());
            verify(abortPublisher, times(1)).prepare(any());
            assertThat(scheduled.snapshot("R-01").abortedMissions()).hasSize(2);
            scheduled.tick("R-01");
            verifyNoInteractions(template);
            verify(abortPublisher, times(1)).publish(any());
        } finally { release.countDown(); scheduled.close(); }
    }
    @Test void interruptionWithoutCloseStopsBeforeWaitingSendAndRetainsBothForRetry() {
        precondition();
        doAnswer(call -> {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("publication interrupted");
        }).when(abortPublisher).publish(any());
        try {
            assertThatThrownBy(() -> tick(96)).hasMessage("publication interrupted");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(abortPublisher, times(1)).publish(any());
        } finally { Thread.interrupted(); }
        doCallRealMethod().when(abortPublisher).publish(any());
        tick(97); tick(100);
        verify(template, times(2)).send(eq(Addresses.EVENTS), any(MessageCreator.class));
        verify(abortPublisher, times(2)).prepare(any());
    }
    @Test void ordinaryActiveSendFailureStillPublishesWaitingAndRetriesOnlyActive() {
        precondition();
        doThrow(new IllegalStateException("broker unavailable")).doCallRealMethod()
                .when(abortPublisher).publish(any());
        assertThatThrownBy(() -> tick(96)).hasMessage("broker unavailable");
        verify(template, times(1)).send(eq(Addresses.EVENTS), any(MessageCreator.class));
        tick(97); tick(100);
        var order = inOrder(abortPublisher);
        order.verify(abortPublisher).publish(argThat(p -> p.traceId().equals("active")));
        order.verify(abortPublisher).publish(argThat(p -> p.traceId().equals("waiting")));
        order.verify(abortPublisher).publish(argThat(p -> p.traceId().equals("active")));
        verify(abortPublisher, times(3)).publish(any());
        verify(template, times(2)).send(eq(Addresses.EVENTS), any(MessageCreator.class));
    }
    @Test void failuresRetryBothImmutablePublicationsWithCappedBackoffWhileDisabled() {
        precondition();
        var attempts = new ArrayList<MissionAbortedPublisher.Publication>();
        doAnswer(call -> { attempts.add(call.getArgument(0)); throw new IllegalStateException("broker unavailable"); })
                .when(abortPublisher).publish(any());
        for (long second : new long[]{96, 97, 99, 103, 111, 119}) {
            assertThatThrownBy(() -> tick(second)).hasMessage("broker unavailable");
            fleet.tick("R-01"); // no retry before due
        }
        assertThat(attempts).hasSize(12);
        for (int i = 0; i < attempts.size(); i++) assertThat(attempts.get(i)).isSameAs(attempts.get(i % 2));
        assertThat(attempts.get(0).payload()).isNotEqualTo(attempts.get(1).payload());
        verify(abortPublisher, times(2)).prepare(any());
        var before = fleet.snapshot("R-01");
        assertThat(before.disabled()).isTrue(); assertThat(before.battery()).isEqualTo(4);
        fleet.accept(SimulationFleetTest.command("R-02", 1, new GridPoint(0, 1)), null, null);
        time.addAndGet(TimeUnit.SECONDS.toNanos(1)); fleet.tick("R-02");
        assertThat(fleet.snapshot("R-02").battery()).isEqualTo(99);
        doCallRealMethod().when(abortPublisher).publish(any());
        tick(127); tick(1000);
        verify(template, times(2)).send(eq(Addresses.EVENTS), any(MessageCreator.class));
        assertThat(fleet.snapshot("R-01")).isEqualTo(before);
        fleet.close(); fleet.tick("R-01");
        verifyNoMoreInteractions(template);
    }
    @Test void successfulWaitingPublicationIsNotRetriedWhenActiveSendFailsAndSlowFailuresDelayFromCompletion() {
        precondition();
        doAnswer(call -> {
            MissionAbortedPublisher.Publication publication = call.getArgument(0);
            if (publication.traceId().equals("active")) {
                time.addAndGet(TimeUnit.SECONDS.toNanos(3));
                throw new IllegalStateException("uncertain commit");
            }
            return call.callRealMethod();
        }).when(abortPublisher).publish(any());
        assertThatThrownBy(() -> tick(96)).hasMessage("uncertain commit");
        fleet.tick("R-01"); // time 99, active retry due 100
        verify(abortPublisher, times(2)).publish(any());
        assertThatThrownBy(() -> tick(100)).hasMessage("uncertain commit");
        verify(abortPublisher, times(3)).publish(any());
        verify(template, times(1)).send(eq(Addresses.EVENTS), any(MessageCreator.class));
        fleet.close(); tick(1000);
        verify(abortPublisher, times(3)).publish(any());
    }
    @Test void encodedBodyAndHeadersStayFrozenIncludingNullableCorrelation() throws Exception {
        precondition(); tick(96);
        var abort = fleet.snapshot("R-01").abortedMissions().getFirst();
        var publication = abortPublisher.prepare(abort);
        var bytes = publication.payload();
        bytes[0] = 0; // caller cannot mutate retained bytes
        var decoded = codec.decode(publication.payload(), MissionAborted.class);
        assertThat(decoded.getEventId()).isEqualTo(abort.eventId());
        assertThat(decoded.getOccurredAt().toEpochMilli()).isEqualTo(abort.occurredAt().toEpochMilli());
        assertThat(decoded.getReason()).isEqualTo(AbortReason.LOW_BATTERY);
        assertThat(decoded.getMissionId()).isEqualTo(abort.execution().command().missionId());
        assertThat(decoded.getDetail()).isEqualTo(abort.detail());
        var session = mock(Session.class); var message = mock(BytesMessage.class);
        when(session.createBytesMessage()).thenReturn(message);
        doAnswer(call -> { call.<MessageCreator>getArgument(1).createMessage(session); return null; })
                .when(template).send(eq(Addresses.EVENTS), any(MessageCreator.class));
        abortPublisher.publish(publication); abortPublisher.publish(publication);
        verify(message, times(2)).writeBytes(eq(publication.payload()));
        verify(message, times(2)).setStringProperty(MessageHeaders.EVENT_TYPE, "MissionAborted");
        verify(message, times(2)).setStringProperty(MessageHeaders.ORDER_ID, decoded.getOrderId());
        verify(message, times(2)).setStringProperty(MessageHeaders.ROBOT_ID, decoded.getRobotId());
        verify(message, times(2)).setStringProperty(MessageHeaders.TRACE_ID, "active");
        verify(message, times(2)).setJMSCorrelationID("active-correlation");
        verify(message, times(2)).setStringProperty("_AMQ_DUPL_ID", "robot-sim:mission-aborted:" + abort.eventId());
        clearInvocations(message);
        abortPublisher.publish(new MissionAbortedPublisher.Publication(publication.payload(), publication.eventId(),
                publication.orderId(), publication.robotId(), null, null));
        verify(message, never()).setStringProperty(eq(MessageHeaders.TRACE_ID), any());
        verify(message).setJMSCorrelationID(null);
    }
    @Test void unrelatedJmsFailureIsNotMistakenForBrokerDuplicateConfirmation() {
        precondition();
        var failure = new org.springframework.jms.UncategorizedJmsException(new JMSException("Duplicate message mentioned in diagnostic"));
        doThrow(failure).when(template).send(eq(Addresses.EVENTS), any(MessageCreator.class));
        assertThatThrownBy(() -> tick(96)).isSameAs(failure);
        assertThatThrownBy(() -> tick(97)).isSameAs(failure);
        verify(template, times(4)).send(eq(Addresses.EVENTS), any(MessageCreator.class));
    }
}
