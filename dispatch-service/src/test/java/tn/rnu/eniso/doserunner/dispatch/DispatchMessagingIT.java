package tn.rnu.eniso.doserunner.dispatch;

import jakarta.jms.*;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.robot.MissionCommand;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.dispatch.facade.*;
import tn.rnu.eniso.doserunner.dispatch.dao.DispatchMessageStore;
import static org.assertj.core.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE, properties={"dispatch.messaging.relay-enabled=false"})
@DirtiesContext
class DispatchMessagingIT {
    @Container static final PostgreSQLContainer DB=new PostgreSQLContainer("postgres:16.16");
    @Container static final GenericContainer<?> BROKER=ArtemisTestBroker.create();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl); r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
        r.add("spring.artemis.broker-url",() -> "tcp://"+BROKER.getHost()+":"+BROKER.getMappedPort(61616)+"?callTimeout=2000&reconnectAttempts=0");
        r.add("spring.artemis.user",() -> "c004"); r.add("spring.artemis.password",() -> "c004-test-password");
    }
    @Autowired tn.rnu.eniso.doserunner.dispatch.config.FleetGrpcServer grpc;
    @Autowired ConnectionFactory factory;
    @Autowired AvroJmsMessages messages;
    @Autowired AvroMessageCodec codec;
    @Autowired JdbcTemplate jdbc;
    @Autowired OutboxRelay relay;
    @Autowired OrderValidatedFacade facade;
    @Autowired DispatchMessageStore store;
    @Autowired DispatchDecisionFacade decisions;
    @Autowired MissionAbortFacade aborts;
    @Autowired MissionCompletionFacade completions;
    @Autowired org.springframework.core.env.Environment environment;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    tn.rnu.eniso.doserunner.dispatch.bo.RoutePlanner routes;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    tn.rnu.eniso.doserunner.dispatch.pres.OrderValidatedListener listener;

    @BeforeEach void reset() {
        jdbc.update("DELETE FROM fleet_reservations");
        jdbc.update("DELETE FROM dispatch_inbox"); jdbc.update("DELETE FROM dispatch_outbox");
        jdbc.update("DELETE FROM dispatch_order_outcome"); jdbc.update("DELETE FROM dispatch_validation");
        jdbc.update("DELETE FROM dispatch_command_sequence"); jdbc.update("DELETE FROM missions");
        jdbc.update("UPDATE robots SET status='IDLE', battery=100");
    }
    @Test void breakdownReassignsAtMostTwiceAndNeverReenablesFailedRobots() {
        var event = OrderValidatedListenerTest.event();
        facade.process(event, "c021");
        for (int attempt = 0; attempt < 3; attempt++) {
            acceptAll();
            var assigned = latestAssignment();
            var abort = abort(assigned);
            aborts.process(abort, "c021");
            aborts.process(abort, "c021");
            aborts.process(MissionAborted.newBuilder(abort).setEventId(UUID.randomUUID().toString()).build(), "c021");
            assertThat(aborts.recoverNext()).isEqualTo(attempt < 2);
        }
        assertThat(count("missions")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM robots WHERE status='OFFLINE'", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE command_state <> 'SUPPRESSED'", Integer.class)).isZero();
    }

    @Test void explicitRaceRejectionCreatesFreshImmutableProposalForTheSameMission() throws Exception {
        facade.process(OrderValidatedListenerTest.event(), "c021"); acceptAll();
        var first = latestAssignment(); aborts.process(abort(first), "c021");
        assertThat(aborts.recoverNext()).isTrue();
        var proposal = latestAssignment();
        assertThat(relay.relayNext()).isTrue();
        var rejected = decision(proposal, DispatchDecisionOutcome.REJECTED, "OTHER_ASSIGNMENT_ACCEPTED");
        decisions.process(rejected);
        var fresh = latestAssignment();
        assertThat(fresh.getEventId()).isNotEqualTo(proposal.getEventId());
        assertThat(fresh.getMissionId()).isEqualTo(proposal.getMissionId());
        assertThat(relay.relayNext()).isTrue();
        try (var connection = factory.createConnection(); var session = connection.createSession();
             var consumer = session.createConsumer(session.createQueue(Addresses.EVENTS + "::" + Addresses.QUEUE_ORDER_SERVICE),
                 "eventType='RobotAssigned' AND orderId='" + fresh.getOrderId() + "'")) {
            connection.start();
            var originalMessage = consumer.receive(5000); var freshMessage = consumer.receive(5000);
            assertThat(originalMessage).isNotNull(); assertThat(freshMessage).isNotNull();
            assertThat(messages.fromMessage(originalMessage, RobotAssigned.class).getEventId()).isEqualTo(proposal.getEventId());
            assertThat(messages.fromMessage(freshMessage, RobotAssigned.class).getEventId()).isEqualTo(fresh.getEventId());
        }
        decisions.process(rejected);
        assertThat(latestAssignment()).isEqualTo(fresh);
        assertThat(count("dispatch_proposal_history")).isEqualTo(3);
        decisions.process(decision(fresh, DispatchDecisionOutcome.ACCEPTED, null));
        decisions.process(decision(first, DispatchDecisionOutcome.ACCEPTED, null));
        assertThat(jdbc.queryForObject("SELECT command_state FROM dispatch_outbox ORDER BY id DESC LIMIT 1", String.class)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT command_state FROM dispatch_outbox ORDER BY id LIMIT 1", String.class)).isEqualTo("SUPPRESSED");
    }

    @Test void noCapacityRemainsDurableUntilAuthoritativeReplacementTimeout() {
        facade.process(OrderValidatedListenerTest.event(), "c021"); acceptAll();
        var first = latestAssignment(); aborts.process(abort(first), "c021");
        jdbc.update("UPDATE robots SET status='OFFLINE'");
        assertThat(aborts.recoverNext()).isFalse();
        var timeout = DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString())
            .setOrderId(first.getOrderId()).setOccurredAt(java.time.Instant.now()).setCausationEventId(UUID.randomUUID().toString())
            .setOutcome(DispatchDecisionOutcome.TIMED_OUT).setReason("DISPATCH_TIMEOUT").build();
        decisions.process(timeout);
        jdbc.update("UPDATE robots SET status='IDLE'");
        assertThat(aborts.recoverNext()).isFalse();
        assertThat(count("missions")).isOne();
    }

    @Test void invalidAbortAndRoutingFailureRollBackWithoutLosingRecovery() {
        facade.process(OrderValidatedListenerTest.event(), "c021"); acceptAll();
        var first = latestAssignment();
        assertThatThrownBy(() -> aborts.process(MissionAborted.newBuilder(abort(first)).setRobotId("wrong").build(), "c021"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(count("dispatch_recovery")).isZero();
        aborts.process(abort(first), "c021");
        org.mockito.Mockito.doThrow(new java.lang.IllegalStateException("route down")).when(routes)
            .plan(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(aborts::recoverNext).isInstanceOf(java.lang.IllegalStateException.class);
        assertThat(count("missions")).isOne();
        org.mockito.Mockito.reset(routes);
        assertThat(aborts.recoverNext()).isTrue();
    }

    @Test void realBrokerAbortAndConcurrentDuplicatesCreateOneReplacement() throws Exception {
        facade.process(OrderValidatedListenerTest.event(), "c021-broker"); acceptAll();
        var first = latestAssignment(); var event = abort(first);
        try (var c = factory.createConnection(); var session = c.createSession();
             var producer = session.createProducer(session.createTopic(Addresses.EVENTS))) {
            var message = messages.toMessage(session, event);
            message.setStringProperty(MessageHeaders.ORDER_ID, event.getOrderId());
            message.setStringProperty(MessageHeaders.TRACE_ID, "c021-broker");
            producer.send(message);
        }
        until(() -> count("dispatch_recovery") == 1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = workers.submit(() -> { start.await(); aborts.process(event, "c021-broker"); return aborts.recoverNext(); });
            var two = workers.submit(() -> { start.await(); aborts.process(event, "c021-broker"); return aborts.recoverNext(); });
            start.countDown();
            assertThat(java.util.List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(true, false);
        }
        assertThat(count("missions")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM missions WHERE status='ASSIGNED'", Integer.class)).isOne();
        assertThat(latestAssignment().getRobotId()).isNotEqualTo(first.getRobotId());
    }

    @Test void legacyRecoveryRequiresReconciliationWithoutBlockingNewOrders() {
        var legacy = OrderValidatedListenerTest.event();
        legacy.setOrderId("00000000-0000-0000-0000-000000000001");
        facade.process(legacy, "legacy"); acceptAll();
        aborts.process(abort(latestAssignment()), "legacy");
        jdbc.update("UPDATE dispatch_validation SET payload = NULL WHERE order_id = ?", UUID.fromString(legacy.getOrderId()));
        var current = OrderValidatedListenerTest.event();
        facade.process(current, "current"); acceptAll();
        aborts.process(abort(latestAssignment()), "current");
        assertThat(aborts.recoverNext()).isTrue();
        assertThat(latestAssignment().getOrderId()).isEqualTo(current.getOrderId());
        assertThat(jdbc.queryForObject("SELECT pending FROM dispatch_recovery WHERE order_id = ?", Boolean.class,
            UUID.fromString(legacy.getOrderId()))).isTrue();
    }

    RobotAssigned latestAssignment() {
        return codec.decode(jdbc.queryForObject("SELECT assigned FROM dispatch_outbox ORDER BY id DESC LIMIT 1", byte[].class), RobotAssigned.class);
    }
    static MissionAborted abort(RobotAssigned assigned) {
        return MissionAborted.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(java.time.Instant.now())
            .setOrderId(assigned.getOrderId()).setMissionId(assigned.getMissionId()).setRobotId(assigned.getRobotId())
            .setReason(AbortReason.LOW_BATTERY).build();
    }

    void acceptAll() {
        for (byte[] bytes : jdbc.queryForList("SELECT assigned FROM dispatch_outbox WHERE command_state = 'WAITING'", byte[].class)) {
            var assigned = codec.decode(bytes, RobotAssigned.class);
            decisions.process(decision(assigned, DispatchDecisionOutcome.ACCEPTED, null));
        }
    }
    static DispatchDecision decision(RobotAssigned assigned, DispatchDecisionOutcome outcome, String reason) {
        return DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(java.time.Instant.now())
            .setOrderId(assigned.getOrderId()).setCausationEventId(assigned.getEventId()).setOutcome(outcome)
            .setMissionId(assigned.getMissionId()).setRobotId(assigned.getRobotId()).setReason(reason).build();
    }
    int count(String table) { return jdbc.queryForObject("SELECT count(*) FROM "+table,Integer.class); }
    void send(OrderValidated e) throws Exception {
        try(var c=factory.createConnection();var s=c.createSession();var p=s.createProducer(s.createTopic(Addresses.EVENTS))) {
            var m=messages.toMessage(s,e); m.setStringProperty(MessageHeaders.ORDER_ID,e.getOrderId());
            m.setStringProperty(MessageHeaders.TRACE_ID,"integration-trace"); p.send(m);
        }
    }
    static void until(BooleanSupplier condition) throws Exception {
        long deadline=System.nanoTime()+Duration.ofSeconds(15).toNanos();
        while(!condition.getAsBoolean() && System.nanoTime()<deadline) Thread.sleep(25);
        assertThat(condition.getAsBoolean()).isTrue();
    }
    @Test void grpcReservationRacesRealArtemisDelivery() throws Exception {
        var e = OrderValidatedListenerTest.event();
        var channel = io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder.forAddress("127.0.0.1", grpc.port())
            .usePlaintext().build();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var reservation = executor.submit(() -> {
                start.await();
                return io.grpc.stub.ClientCalls.blockingUnaryCall(channel,
                    tn.rnu.eniso.doserunner.contracts.grpc.FleetServiceDescriptors.RESERVE_ROBOT,
                    io.grpc.CallOptions.DEFAULT.withDeadlineAfter(15, TimeUnit.SECONDS),
                    new tn.rnu.eniso.doserunner.contracts.grpc.ReserveRequest(
                        new tn.rnu.eniso.doserunner.contracts.common.OrderRef(e.getOrderId()),
                        e.getDestination(), e.getControlled(), 120));
            });
            var publication = executor.submit(() -> { start.await(); send(e); return true; });
            start.countDown(); publication.get(20, TimeUnit.SECONDS);
            var reply = reservation.get(20, TimeUnit.SECONDS);
            until(() -> count("dispatch_inbox") == 1);
            assertThat(count("missions")).isOne(); assertThat(count("dispatch_outbox")).isOne();
            assertThat(reply.getRobot().getRobotId())
                .isEqualTo(jdbc.queryForObject("SELECT robot_id FROM missions", String.class));
            assertThat(relay.relayNext()).isTrue();
        } finally { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
    }

    @Test void consumesPublishesAndDeduplicatesRealAvroMessages() throws Exception {
        var e=OrderValidatedListenerTest.event();
        try(var c=factory.createConnection();var s=c.createSession()) {
            c.start();
            var events=s.createConsumer(s.createQueue(Addresses.EVENTS+"::"+Addresses.QUEUE_ORDER_SERVICE),
                    "eventType='RobotAssigned' AND orderId='"+e.getOrderId()+"'");
            var commands=s.createConsumer(s.createQueue(Addresses.ROBOT_COMMANDS),"orderId='"+e.getOrderId()+"'");
            send(e); until(() -> count("dispatch_inbox")==1);
            assertThat(count("missions")).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT status FROM robots WHERE id='R-01'",String.class)).isEqualTo("BUSY");
            assertThat(relay.relayNext()).isTrue();
            byte[] committedAssigned = jdbc.queryForObject("SELECT assigned FROM dispatch_outbox", byte[].class);
            byte[] committedCommand = jdbc.queryForObject("SELECT command FROM dispatch_outbox", byte[].class);
            org.mockito.Mockito.doThrow(new RuntimeException("synthetic routing outage")).when(routes)
                .plan(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
            var am=events.receive(5000);
            assertThat(commands.receive(250)).as("no command before authority acceptance").isNull();
            assertThat(relay.relayNext()).isFalse();
            acceptAll(); assertThat(relay.relayNext()).isTrue();
            var cm=commands.receive(5000);
            assertThat(am).isInstanceOf(BytesMessage.class); assertThat(cm).isInstanceOf(BytesMessage.class);
            var assigned=messages.fromMessage(am,RobotAssigned.class);
            var command=messages.fromMessage(cm,MissionCommand.class);
            assertThat(assigned.getOrderId()).isEqualTo(e.getOrderId());
            assertThat(UUID.fromString(assigned.getEventId())).isNotNull();
            assertThat(assigned.getRobotId()).isEqualTo("R-01");
            assertThat(assigned.getEtaSeconds()).isEqualTo(5);
            assertThat(assigned.getPath()).containsExactly(new tn.rnu.eniso.doserunner.contracts.common.GridPoint(0,0),
                    new tn.rnu.eniso.doserunner.contracts.common.GridPoint(1,0),new tn.rnu.eniso.doserunner.contracts.common.GridPoint(2,0),
                    new tn.rnu.eniso.doserunner.contracts.common.GridPoint(2,1),new tn.rnu.eniso.doserunner.contracts.common.GridPoint(2,2),
                    new tn.rnu.eniso.doserunner.contracts.common.GridPoint(2,3));
            assertThat(command.getMissionId()).isEqualTo(assigned.getMissionId());
            assertThat(command.getWaypoints()).isEqualTo(assigned.getPath().subList(1,6));
            assertThat(command.getSeq()).isEqualTo(1); assertThat(command.getCompartmentCode()).isEqualTo("C1");
            for(var m:new Message[]{am,cm}) {
                assertThat(m.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("integration-trace");
                assertThat(m.getStringProperty(MessageHeaders.ORDER_ID)).isEqualTo(e.getOrderId());
                assertThat(m.getJMSDeliveryMode()).isEqualTo(DeliveryMode.PERSISTENT);
                assertThat(m.getStringProperty("_AMQ_DUPL_ID")).isNotBlank();
            }
            assertThat(cm.getStringProperty(MessageHeaders.GROUP_ID)).isEqualTo("R-01");
            assertThat(cm.getStringProperty(MessageHeaders.ROBOT_ID)).isEqualTo("R-01");
            assertThat(cm.getStringProperty(MessageHeaders.EVENT_TYPE)).isEqualTo("MissionCommand");
            // Simulate broker commit followed by a crash before the outbox DB commit.
            jdbc.update("UPDATE dispatch_outbox SET sent_at=NULL");
            assertThat(relay.relayNext()).isTrue();
            assertThat(events.receive(500)).isNull(); assertThat(commands.receive(500)).isNull();
            var duplicateDone=new CountDownLatch(1);
            org.mockito.Mockito.doAnswer(call -> {
                try { return call.callRealMethod(); } finally { duplicateDone.countDown(); }
            }).when(listener).onMessage(org.mockito.ArgumentMatchers.any(Message.class));
            send(e);
            assertThat(duplicateDone.await(5,TimeUnit.SECONDS)).isTrue();
            org.mockito.Mockito.reset(listener);
            facade.process(e,"different-trace");
            var another=OrderValidated.newBuilder(e).setEventId(UUID.randomUUID().toString()).build();
            facade.process(another,"trace");
            assertThat(count("dispatch_inbox")).isEqualTo(3); assertThat(count("dispatch_outbox")).isEqualTo(1);
            assertThat(count("missions")).isEqualTo(1); assertThat(relay.relayNext()).isFalse();
            assertThat(jdbc.queryForObject("SELECT assigned FROM dispatch_outbox", byte[].class)).isEqualTo(committedAssigned);
            assertThat(jdbc.queryForObject("SELECT command FROM dispatch_outbox", byte[].class)).isEqualTo(committedCommand);
        }
    }
    @Test void concurrentDuplicatesAndSequencePersistence() throws Exception {
        var e=OrderValidatedListenerTest.event();
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(() -> facade.process(e,"trace"));
            var second=executor.submit(() -> facade.process(e,"trace"));
            first.get(10,TimeUnit.SECONDS); second.get(10,TimeUnit.SECONDS);
        }
        assertThat(count("missions")).isEqualTo(1); assertThat(count("dispatch_outbox")).isEqualTo(1);
        jdbc.update("UPDATE robots SET status='IDLE' WHERE id='R-01'");
        jdbc.update("UPDATE missions SET status='COMPLETED' WHERE robot_id='R-01'");
        facade.process(OrderValidatedListenerTest.event(),"trace");
        assertThat(jdbc.queryForList("SELECT command_seq FROM dispatch_outbox ORDER BY id",Integer.class)).containsExactly(1,2);
        assertThatThrownBy(() -> facade.process(OrderValidated.newBuilder(e).setControlled(false).build(),"trace"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Conflicting");
    }
    @Test void databaseFailureRollsBackAllEffects() {
        jdbc.execute("CREATE FUNCTION reject_outbox() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic DB failure'; END $$");
        jdbc.execute("CREATE TRIGGER reject_outbox BEFORE INSERT ON dispatch_outbox FOR EACH ROW EXECUTE FUNCTION reject_outbox()");
        try {
            assertThatThrownBy(() -> facade.process(OrderValidatedListenerTest.event(),"trace")).isInstanceOf(RuntimeException.class);
            for(String table:new String[]{"missions","dispatch_inbox","dispatch_outbox","dispatch_command_sequence"}) assertThat(count(table)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM robots WHERE status='BUSY'",Integer.class)).isZero();
        } finally { jdbc.execute("DROP TRIGGER reject_outbox ON dispatch_outbox"); jdbc.execute("DROP FUNCTION reject_outbox()"); }
    }
    @Test void brokerFailureRetainsPendingForRecovery() throws Exception {
        facade.process(OrderValidatedListenerTest.event(),"trace");
        assertThat(relay.relayNext()).isTrue(); acceptAll();
        try(var wrong=new org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory(
                "tcp://"+BROKER.getHost()+":"+BROKER.getMappedPort(61616),"wrong-user","wrong-password")) {
            var template=new org.springframework.jms.core.JmsTemplate(wrong); template.setSessionTransacted(true);
            var failing=new tn.rnu.eniso.doserunner.dispatch.messaging.DispatchEventPublisher(template,codec,messages);
            var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource());
            assertThatThrownBy(() -> new org.springframework.transaction.support.TransactionTemplate(manager)
                    .execute(status -> { new OutboxRelay(store,failing).relayNext(); return null; })).isInstanceOf(RuntimeException.class);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE sent_at IS NULL",Integer.class)).isOne();
        assertThat(relay.relayNext()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE sent_at IS NULL",Integer.class)).isZero();
    }

    @Test void haReconnectHoldsDatabaseCoordinationLockUntilPublicationSettles() throws Exception {
        facade.process(OrderValidatedListenerTest.event(), "c018-lock-probe");
        assertThat(relay.relayNext()).isTrue(); acceptAll();
        String url = "tcp://" + BROKER.getHost() + ":" + BROKER.getMappedPort(61616)
            + "?ha=true&reconnectAttempts=-1&initialConnectAttempts=0&callTimeout=2000"
            + "&clientFailureCheckPeriod=250&connectionTTL=1000";
        try (var ha = new org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory(url,
                "c004", "c004-test-password")) {
            var cached = new org.springframework.jms.connection.CachingConnectionFactory(ha);
            cached.setReconnectOnException(false);
            var template = new org.springframework.jms.core.JmsTemplate(cached);
            template.setSessionTransacted(true);
            var publisher = new tn.rnu.eniso.doserunner.dispatch.messaging.DispatchEventPublisher(template, codec, messages);
            var manager = new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource());
            var transaction = new org.springframework.transaction.support.TransactionTemplate(manager);
            var executor = Executors.newSingleThreadExecutor();
            var docker = BROKER.getDockerClient();
            boolean paused = false;
            try {
                // Establish the actual connection first; initial connection attempts remain finite.
                try (var c = cached.createConnection(); var session = c.createSession(true, Session.SESSION_TRANSACTED)) {
                    session.commit();
                }
                docker.pauseContainerCmd(BROKER.getContainerId()).exec(); paused = true;
                long started = System.nanoTime();
                var publication = executor.submit(() -> transaction.execute(status -> new OutboxRelay(store, publisher).relayNext()));
                until(() -> jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() "
                    + "AND state='idle in transaction' AND query LIKE '%dispatch_outbox%'", Integer.class) > 0);
                Thread.sleep(2500); // Observe beyond callTimeout, after the client enters unlimited reconnect.
                try (var competing = jdbc.getDataSource().getConnection(); var statement = competing.createStatement()) {
                    competing.setAutoCommit(false);
                    statement.execute("SET LOCAL lock_timeout='500ms'");
                    assertThatThrownBy(() -> statement.executeQuery("SELECT id FROM dispatch_message_lock WHERE id=1 FOR UPDATE"))
                        .isInstanceOf(java.sql.SQLException.class).hasMessageContaining("lock timeout");
                    competing.rollback();
                }
                assertThat(publication.isDone()).as("relay still waiting for unavailable broker").isFalse();
                long observed = Duration.ofNanos(System.nanoTime() - started).toMillis();
                System.out.println("C018 HA broker unavailable: coordination lock held >= " + observed
                    + "ms; competing transaction timed out at 500ms; reconnectAttempts=-1");
                docker.unpauseContainerCmd(BROKER.getContainerId()).exec(); paused = false;
                try { publication.get(20, TimeUnit.SECONDS); }
                catch (ExecutionException uncertain) {
                    assertThat(uncertain.getCause()).isInstanceOf(RuntimeException.class);
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE sent_at IS NULL", Integer.class)).isOne();
                }
            } finally {
                if (paused) docker.unpauseContainerCmd(BROKER.getContainerId()).exec();
                cached.destroy(); executor.shutdownNow();
                assertThat(executor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            }
        }
        // A fresh transaction can take the lock and recover an uncertain publication with its stable IDs.
        relay.relayNext();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE sent_at IS NULL", Integer.class)).isZero();
    }
    @Test void rejectsInvalidPayloadsAndUnavailableFleetThroughRollbackAndDlq() throws Exception {
        for(int kind=0;kind<5;kind++) {
            var attempts=new CopyOnWriteArrayList<Integer>();
            var redelivered=new CopyOnWriteArrayList<Boolean>();
            var entered=new Semaphore(0);
            var failDelivery=new Semaphore(0);
            org.mockito.Mockito.doAnswer(call -> {
                Message incoming=call.getArgument(0);
                attempts.add(incoming.getIntProperty("JMSXDeliveryCount"));
                redelivered.add(incoming.getJMSRedelivered());
                // Hold the real listener before failure so the DLQ can be checked at every attempt.
                entered.release();
                assertThat(failDelivery.tryAcquire(10,TimeUnit.SECONDS)).isTrue();
                return call.callRealMethod();
            }).when(listener).onMessage(org.mockito.ArgumentMatchers.any(Message.class));
            String probe=UUID.randomUUID().toString();
            if(kind==4) jdbc.update("UPDATE robots SET battery=0");
            try(var c=factory.createConnection();var s=c.createSession();
                var p=s.createProducer(s.createTopic(Addresses.EVENTS));
                var dlq=s.createConsumer(s.createQueue(Addresses.DLQ),"probeId='"+probe+"'")) {
                c.start(); Message m;
                if(kind==0) { var bytes=s.createBytesMessage(); bytes.writeBytes(new byte[]{1,2,3}); m=bytes; }
                else if(kind==1) m=s.createTextMessage("unsupported");
                else { var event=OrderValidatedListenerTest.event(); if(kind==2) event.setOrderId("invalid-uuid");
                    m=messages.toMessage(s,event); if(kind==3) m.setStringProperty(MessageHeaders.ORDER_ID,"conflict"); }
                m.setStringProperty(MessageHeaders.EVENT_TYPE,"OrderValidated");
                m.setStringProperty(MessageHeaders.TRACE_ID,"poison-trace-"+probe);
                m.setJMSCorrelationID(probe);
                m.setStringProperty("probeId",probe); p.send(m);
                long failedAt=0;
                for(int attempt=1;attempt<=3;attempt++) {
                    assertThat(entered.tryAcquire(8,TimeUnit.SECONDS)).as("kind %s delivery %s",kind,attempt).isTrue();
                    if(attempt>1) assertThat(System.nanoTime()-failedAt)
                            .isGreaterThanOrEqualTo(Duration.ofMillis(attempt==2 ? 800 : 1600).toNanos());
                    assertThat(attempts).hasSize(attempt);
                    assertThat(dlq.receive(100)).as("DLQ before failure %s of kind %s",attempt,kind).isNull();
                    failedAt=System.nanoTime();
                    failDelivery.release();
                }
                var dead=dlq.receive(15000); assertThat(dead).as("poison kind %s",kind).isNotNull();
                assertThat(dead.getStringProperty("_AMQ_ORIG_ADDRESS")).isEqualTo(Addresses.EVENTS);
                assertThat(dead.getStringProperty("_AMQ_ORIG_QUEUE")).isEqualTo(Addresses.QUEUE_DISPATCH_SERVICE);
                assertThat(dead.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("poison-trace-"+probe);
                assertThat(dead.getJMSCorrelationID()).isEqualTo(probe);
                if(m instanceof BytesMessage bytes) {
                    bytes.reset();
                    assertThat(dead.getBody(byte[].class)).isEqualTo(bytes.getBody(byte[].class));
                } else assertThat(dead.getBody(String.class)).isEqualTo("unsupported");
                assertThat(entered.tryAcquire(2500,TimeUnit.MILLISECONDS)).as("no fourth delivery").isFalse();
                assertThat(dlq.receive(250)).as("one dead letter only").isNull();
                assertThat(attempts).containsExactly(1,2,3);
                assertThat(redelivered).containsExactly(false,true,true);
                System.out.println("C009 poison kind="+kind+": listener attempts 1/2/3, delayed retries, one DLQ copy, no fourth delivery");
            } finally {
                failDelivery.release(4);
                org.mockito.Mockito.reset(listener);
            }
            for(String table:new String[]{"missions","dispatch_inbox","dispatch_outbox","dispatch_command_sequence"})
                assertThat(count(table)).as(table).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM robots WHERE status='BUSY'",Integer.class)).isZero();
        }
    }
    @Test void newApplicationContextRecoversPendingAndRetainsSequenceAndInbox() throws Exception {
        var e=OrderValidatedListenerTest.event();
        facade.process(e,"restart-trace");
        acceptAll();
        var args=new String[]{"--spring.datasource.url="+DB.getJdbcUrl(),
                "--spring.datasource.username="+DB.getUsername(),"--spring.datasource.password="+DB.getPassword(),
                "--spring.artemis.broker-url=tcp://"+BROKER.getHost()+":"+BROKER.getMappedPort(61616),
                "--spring.artemis.user=c004","--spring.artemis.password=c004-test-password",
                "--dispatch.messaging.listener-enabled=false","--dispatch.messaging.relay-enabled=true",
                "--dispatch.messaging.relay-delay-ms=50", "--dispatch.grpc.port=0",
                "--dispatch.strategy="+environment.getProperty("dispatch.strategy", "v1")};
        try(var restarted=new org.springframework.boot.builder.SpringApplicationBuilder(DispatchServiceApplication.class)
                .web(org.springframework.boot.WebApplicationType.NONE).run(args)) {
            until(() -> jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE sent_at IS NULL",Integer.class)==0);
            var recovered=restarted.getBean(OrderValidatedFacade.class);
            recovered.process(e,"trace");
            assertThat(count("missions")).isOne(); assertThat(count("dispatch_outbox")).isOne();
            jdbc.update("UPDATE robots SET status='IDLE' WHERE id='R-01'");
            jdbc.update("UPDATE missions SET status='COMPLETED' WHERE robot_id='R-01'");
            recovered.process(OrderValidatedListenerTest.event(),"trace");
            acceptAll();
            until(() -> jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE sent_at IS NULL",Integer.class)==0);
            assertThat(jdbc.queryForList("SELECT command_seq FROM dispatch_outbox ORDER BY id",Integer.class)).containsExactly(1,2);
        }
    }
    @Test void validatesFieldsMappingsAndSequenceOverflowWithoutPartialWrites() {
        var valid=OrderValidatedListenerTest.event();
        var blank=OrderValidated.newBuilder(valid).setPharmacistId(" ").build();
        assertThatThrownBy(() -> facade.process(blank,"trace")).isInstanceOf(IllegalArgumentException.class);
        var invalid=OrderValidated.newBuilder(valid).setEventId("1-1-1-1-1").build();
        assertThatThrownBy(() -> facade.process(invalid,"trace")).isInstanceOf(IllegalArgumentException.class);
        var destination=OrderValidated.newBuilder(valid).build();
        destination.getDestination().getPoint().setX(-1);
        assertThatThrownBy(() -> facade.process(destination,"trace")).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("INSERT INTO dispatch_command_sequence VALUES ('R-01',2147483647)");
        assertThatThrownBy(() -> facade.process(OrderValidatedListenerTest.event(),"trace")).isInstanceOf(RuntimeException.class);
        assertThat(count("missions")).isZero(); assertThat(count("dispatch_inbox")).isZero();
        assertThat(jdbc.queryForObject("SELECT last_value FROM dispatch_command_sequence WHERE robot_id='R-01'",Integer.class))
                .isEqualTo(Integer.MAX_VALUE);
        jdbc.update("UPDATE robots SET status='OFFLINE' WHERE id<>'R-03'");
        jdbc.update("UPDATE robots SET id='R-NO-MAPPING' WHERE id='R-03'");
        try {
            assertThatThrownBy(() -> facade.process(OrderValidatedListenerTest.event(),"trace"))
                    .isInstanceOf(java.lang.IllegalStateException.class).hasMessageContaining("Missing compartment");
            assertThat(count("missions")).isZero(); assertThat(count("dispatch_outbox")).isZero();
        } finally { jdbc.update("UPDATE robots SET id='R-03' WHERE id='R-NO-MAPPING'"); }
    }
    @Test void databaseCommitFailureAfterJmsCommitRetriesTheSameCommand() throws Exception {
        var e=OrderValidatedListenerTest.event(); facade.process(e,"trace");
        assertThat(relay.relayNext()).isTrue(); acceptAll();
        jdbc.execute("CREATE FUNCTION reject_sent_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic relay commit failure'; END $$");
        jdbc.execute("CREATE CONSTRAINT TRIGGER reject_sent_commit AFTER UPDATE ON dispatch_outbox "
                +"DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION reject_sent_commit()");
        try {
            assertThatThrownBy(() -> relay.relayNext()).isInstanceOf(RuntimeException.class)
                    .hasStackTraceContaining("synthetic relay commit failure");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE sent_at IS NULL",Integer.class)).isOne();
        } finally {
            jdbc.execute("DROP TRIGGER reject_sent_commit ON dispatch_outbox"); jdbc.execute("DROP FUNCTION reject_sent_commit()");
        }
        assertThat(relay.relayNext()).isTrue();
        try(var c=factory.createConnection();var session=c.createSession();
            var commands=session.createConsumer(session.createQueue(Addresses.ROBOT_COMMANDS),"orderId='"+e.getOrderId()+"'")) {
            c.start(); assertThat(commands.receive(5000)).isNotNull(); assertThat(commands.receive(500)).isNull();
        }
    }
    @Test void deliveryOverRealBrokerCompletesMissionAndFreesRobotForLaterOrders() throws Exception {
        var robots = new java.util.ArrayList<String>();
        for (int i = 0; i < 3; i++) {
            facade.process(OrderValidatedListenerTest.event(), "c-complete");
            acceptAll();
            robots.add(latestAssignment().getRobotId());
        }
        assertThat(robots).containsExactlyInAnyOrder("R-01", "R-02", "R-03");
        var exhausted = OrderValidatedListenerTest.event();
        assertThatThrownBy(() -> facade.process(exhausted, "c-complete")).isInstanceOf(RuntimeException.class);

        var first = codec.decode(jdbc.queryForObject("SELECT assigned FROM dispatch_outbox ORDER BY id LIMIT 1",
            byte[].class), RobotAssigned.class);
        var delivered = DeliveryConfirmed.newBuilder().setEventId(UUID.randomUUID().toString())
            .setOccurredAt(java.time.Instant.now()).setOrderId(first.getOrderId()).setRobotId(first.getRobotId())
            .setNurseId("demo-nurse").build();
        int inbox = count("dispatch_inbox");
        try (var c = factory.createConnection(); var s = c.createSession();
             var p = s.createProducer(s.createTopic(Addresses.EVENTS))) {
            for (int copy = 0; copy < 2; copy++) {
                var m = messages.toMessage(s, delivered);
                m.setStringProperty(MessageHeaders.ORDER_ID, delivered.getOrderId());
                m.setStringProperty(MessageHeaders.TRACE_ID, "c-complete");
                p.send(m);
            }
        }
        until(() -> "COMPLETED".equals(jdbc.queryForObject("SELECT status FROM missions WHERE order_id = ?::uuid",
            String.class, first.getOrderId())));
        until(() -> count("dispatch_inbox") == inbox + 1);
        assertThat(jdbc.queryForObject("SELECT status FROM robots WHERE id = ?", String.class, first.getRobotId()))
            .isEqualTo("IDLE");

        var next = OrderValidatedListenerTest.event();
        facade.process(next, "c-complete");
        acceptAll();
        assertThat(latestAssignment().getRobotId()).isEqualTo(first.getRobotId());

        var wrongRobot = DeliveryConfirmed.newBuilder(delivered).setEventId(UUID.randomUUID().toString())
            .setOrderId(next.getOrderId()).setRobotId("R-99").build();
        assertThatThrownBy(() -> completions.process(wrongRobot)).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM missions WHERE order_id = ?::uuid", String.class,
            next.getOrderId())).isEqualTo("ASSIGNED");
    }
    @Test void brokerFilterPreventsUnrelatedEventsEnteringDispatchQueue() throws Exception {
        String probe=UUID.randomUUID().toString();
        try(var c=factory.createConnection();var s=c.createSession();
            var p=s.createProducer(s.createTopic(Addresses.EVENTS))) {
            var m=s.createBytesMessage(); m.setStringProperty(MessageHeaders.EVENT_TYPE,"OrderPlaced");
            m.setStringProperty("probeId",probe); p.send(m);
            var browser=s.createBrowser(s.createQueue(Addresses.EVENTS+"::dispatch-service"),"probeId='"+probe+"'");
            assertThat(browser.getEnumeration().hasMoreElements()).isFalse();
            var other=s.createConsumer(s.createQueue(Addresses.EVENTS+"::order-service"),"probeId='"+probe+"'");
            c.start(); assertThat(other.receive(5000)).isNotNull();
        }
    }
    RobotAssigned assigned() {
        return codec.decode(jdbc.queryForObject("SELECT assigned FROM dispatch_outbox ORDER BY id LIMIT 1", byte[].class), RobotAssigned.class);
    }
    static DispatchDecision timeout(String orderId) {
        return DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(java.time.Instant.now())
            .setOrderId(orderId).setCausationEventId(UUID.randomUUID().toString())
            .setOutcome(DispatchDecisionOutcome.TIMED_OUT).setReason("DISPATCH_TIMEOUT").build();
    }
    String gate() { return jdbc.queryForObject("SELECT command_state FROM dispatch_outbox ORDER BY id LIMIT 1", String.class); }

    @Test void realDecisionDeliveryIsRequiredBeforePhysicalCommandPublication() throws Exception {
        var event = OrderValidatedListenerTest.event(); facade.process(event, "gate-trace");
        try (var c = factory.createConnection(); var session = c.createSession();
             var commands = session.createConsumer(session.createQueue(Addresses.ROBOT_COMMANDS), "orderId='" + event.getOrderId() + "'")) {
            c.start();
            assertThat(gate()).isEqualTo("WAITING");
            assertThat(relay.relayNext()).isTrue();
            assertThat(relay.relayNext()).isFalse();
            assertThat(commands.receive(250)).isNull();
            var acceptance = decision(assigned(), DispatchDecisionOutcome.ACCEPTED, null);
            try (var producer = session.createProducer(session.createTopic(Addresses.EVENTS))) {
                var message = messages.toMessage(session, acceptance);
                message.setStringProperty(MessageHeaders.ORDER_ID, event.getOrderId());
                message.setStringProperty(MessageHeaders.TRACE_ID, "gate-trace");
                producer.send(message);
            }
            until(() -> gate().equals("READY"));
            assertThat(relay.relayNext()).isTrue();
            var command = commands.receive(5000);
            assertThat(command).isNotNull();
            assertThat(messages.fromMessage(command, MissionCommand.class).getMissionId()).isEqualTo(acceptance.getMissionId());
            assertThat(relay.relayNext()).isFalse();
            assertThat(commands.receive(250)).isNull();
        }
    }

    @Test void timeoutBeforeValidationReleasesHoldAndPreventsLateMission() {
        var event = OrderValidatedListenerTest.event();
        var request = new tn.rnu.eniso.doserunner.contracts.grpc.ReserveRequest(
            new tn.rnu.eniso.doserunner.contracts.common.OrderRef(event.getOrderId()), event.getDestination(), event.getControlled(), 120);
        var fleet = fleetFacade;
        assertThat(fleet.reserve(request).getReserved()).isTrue();
        var timedOut = timeout(event.getOrderId()); decisions.process(timedOut); decisions.process(timedOut);
        assertThat(jdbc.queryForObject("SELECT expires_at <= CURRENT_TIMESTAMP FROM fleet_reservations", Boolean.class)).isTrue();
        assertThat(fleet.reserve(request).getReserved()).isFalse();
        facade.process(event, "late");
        facade.process(OrderValidated.newBuilder(event).setEventId(UUID.randomUUID().toString()).build(), "late-replay");
        assertThat(count("missions")).isZero(); assertThat(count("dispatch_command_sequence")).isZero();
        assertThat(relay.relayNext()).isFalse(); assertThat(count("dispatch_order_outcome")).isOne();
    }
    @Autowired DispatchFacade fleetFacade;

    @Test void delayedOfferLosesToTimeoutAndReleasesOnlyItsReservation() throws Exception {
        var event = OrderValidatedListenerTest.event(); facade.process(event, "delayed-offer");
        var candidate = assigned();
        var timedOut = timeout(event.getOrderId()); decisions.process(timedOut);
        assertThat(gate()).isEqualTo("SUPPRESSED");
        assertThat(jdbc.queryForObject("SELECT status FROM missions", String.class)).isEqualTo("ABORTED");
        assertThat(jdbc.queryForObject("SELECT status FROM robots WHERE id = ?", String.class, candidate.getRobotId())).isEqualTo("IDLE");
        decisions.process(decision(candidate, DispatchDecisionOutcome.REJECTED, "DISPATCH_TIMEOUT"));
        assertThat(relay.relayNext()).isFalse();
        facade.process(OrderValidated.newBuilder(event).setEventId(UUID.randomUUID().toString()).build(), "replay");
        assertThat(count("missions")).isOne();
        var next = OrderValidatedListenerTest.event(); facade.process(next, "next-order");
        assertThat(jdbc.queryForList("SELECT command_seq FROM dispatch_outbox ORDER BY id", Integer.class)).containsExactly(1, 2);
    }

    @Test void timeoutAfterOfferSendAndOfflineStatusRemainSafe() {
        var event = OrderValidatedListenerTest.event(); facade.process(event, "trace");
        assertThat(relay.relayNext()).isTrue();
        jdbc.update("UPDATE robots SET status='OFFLINE' WHERE id = ?", assigned().getRobotId());
        decisions.process(timeout(event.getOrderId()));
        assertThat(gate()).isEqualTo("SUPPRESSED"); assertThat(relay.relayNext()).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM robots WHERE id = ?", String.class, assigned().getRobotId())).isEqualTo("OFFLINE");
    }

    @Test void duplicateAcceptanceIsStableAndContradictionsCannotReleaseRobot() {
        facade.process(OrderValidatedListenerTest.event(), "accepted");
        var candidate = assigned(); var accepted = decision(candidate, DispatchDecisionOutcome.ACCEPTED, null);
        decisions.process(accepted); decisions.process(accepted);
        decisions.process(DispatchDecision.newBuilder(accepted).setEventId(UUID.randomUUID().toString()).build());
        assertThat(count("dispatch_order_outcome")).isOne(); assertThat(gate()).isEqualTo("READY");
        assertThatThrownBy(() -> decisions.process(timeout(candidate.getOrderId())))
            .hasMessageContaining("Conflicting authoritative");
        assertThatThrownBy(() -> decisions.process(decision(candidate, DispatchDecisionOutcome.REJECTED, "DISPATCH_TIMEOUT")))
            .hasMessageContaining("Conflicting authoritative");
        assertThatThrownBy(() -> decisions.process(DispatchDecision.newBuilder(accepted).setReason("altered").build()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM robots WHERE id = ?", String.class, candidate.getRobotId())).isEqualTo("BUSY");
        assertThat(jdbc.queryForObject("SELECT decision_id FROM dispatch_outbox", UUID.class)).isEqualTo(UUID.fromString(accepted.getEventId()));
    }

    @Test void invalidAndMismatchedDecisionsNeverOpenGate() {
        facade.process(OrderValidatedListenerTest.event(), "trace");
        var valid = decision(assigned(), DispatchDecisionOutcome.ACCEPTED, null);
        for (var invalid : java.util.List.of(
            DispatchDecision.newBuilder(valid).setOutcome(DispatchDecisionOutcome.UNKNOWN).build(),
            DispatchDecision.newBuilder(valid).setRobotId("other").build(),
            DispatchDecision.newBuilder(valid).setMissionId(UUID.randomUUID().toString()).build(),
            DispatchDecision.newBuilder(valid).setCausationEventId(UUID.randomUUID().toString()).build())) {
            assertThatThrownBy(() -> decisions.process(invalid)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(gate()).isEqualTo("WAITING"); assertThat(count("dispatch_order_outcome")).isZero();
        assertThatThrownBy(() -> jdbc.update("UPDATE dispatch_outbox SET command_state='READY'"))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE dispatch_outbox SET command_state='READY',decision_id=gen_random_uuid()"))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test void decisionFailureRollsBackSuppressionMissionRobotAndInbox() {
        var event = OrderValidatedListenerTest.event(); facade.process(event, "trace");
        jdbc.execute("CREATE FUNCTION reject_decision_inbox() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'decision rollback'; END $$");
        jdbc.execute("CREATE TRIGGER reject_decision_inbox BEFORE INSERT ON dispatch_inbox FOR EACH ROW EXECUTE FUNCTION reject_decision_inbox()");
        try {
            assertThatThrownBy(() -> decisions.process(timeout(event.getOrderId()))).hasStackTraceContaining("decision rollback");
            assertThat(gate()).isEqualTo("WAITING"); assertThat(count("dispatch_order_outcome")).isZero();
            assertThat(jdbc.queryForObject("SELECT status FROM missions", String.class)).isEqualTo("ASSIGNED");
            assertThat(jdbc.queryForObject("SELECT status FROM robots WHERE id = ?", String.class, assigned().getRobotId())).isEqualTo("BUSY");
            assertThat(count("dispatch_inbox")).isOne();
        } finally {
            jdbc.execute("DROP TRIGGER reject_decision_inbox ON dispatch_inbox"); jdbc.execute("DROP FUNCTION reject_decision_inbox()");
        }
    }

    @Test void waitingWorkDoesNotBlockAnAcceptedLaterOrder() {
        var first = OrderValidatedListenerTest.event(); var second = OrderValidatedListenerTest.event();
        facade.process(first, "first"); facade.process(second, "second");
        assertThat(relay.relayNext()).isTrue(); assertThat(relay.relayNext()).isTrue();
        var candidate = codec.decode(jdbc.queryForObject("SELECT assigned FROM dispatch_outbox WHERE order_id = ?",
            byte[].class, UUID.fromString(second.getOrderId())), RobotAssigned.class);
        decisions.process(decision(candidate, DispatchDecisionOutcome.ACCEPTED, null));
        assertThat(relay.relayNext()).isTrue();
        assertThat(jdbc.queryForList("SELECT sent_at IS NOT NULL FROM dispatch_outbox ORDER BY id", Boolean.class)).containsExactly(false, true);
        assertThat(relay.relayNext()).isFalse();
    }

    @Test void newValidationUuidCannotChangeInitialLifecycle() {
        var event = OrderValidatedListenerTest.event(); facade.process(event, "trace");
        var conflict = OrderValidated.newBuilder(event).setEventId(UUID.randomUUID().toString()).setControlled(!event.getControlled()).build();
        assertThatThrownBy(() -> facade.process(conflict, "trace")).hasMessageContaining("Conflicting validation lifecycle");
        assertThat(count("missions")).isOne(); assertThat(count("dispatch_inbox")).isOne();
    }

    @Test void concurrentTimeoutAndValidationCannotProduceAnEligibleCommand() throws Exception {
        var event = OrderValidatedListenerTest.event(); var timedOut = timeout(event.getOrderId());
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var validation = executor.submit(() -> { start.await(); facade.process(event, "concurrent"); return true; });
            var decision = executor.submit(() -> { start.await(); decisions.process(timedOut); return true; });
            start.countDown(); validation.get(10, TimeUnit.SECONDS); decision.get(10, TimeUnit.SECONDS);
        }
        assertThat(relay.relayNext()).isFalse();
        assertThat(count("dispatch_order_outcome")).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM robots WHERE status='BUSY'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE command_state <> 'SUPPRESSED'", Integer.class)).isZero();
    }

    @Test void sameDecisionUuidWithChangedValidPayloadIsAConflict() {
        facade.process(OrderValidatedListenerTest.event(), "trace");
        var accepted = decision(assigned(), DispatchDecisionOutcome.ACCEPTED, null); decisions.process(accepted);
        var conflict = DispatchDecision.newBuilder(accepted).setOccurredAt(accepted.getOccurredAt().plusSeconds(1)).build();
        assertThatThrownBy(() -> decisions.process(conflict)).hasMessageContaining("Conflicting eventId reuse");
        assertThat(gate()).isEqualTo("READY"); assertThat(count("dispatch_order_outcome")).isOne();
    }

    @Test void acceptanceBeforeOfferSentMarkerRecoversBothPhasesSeparately() throws Exception {
        var event = OrderValidatedListenerTest.event(); facade.process(event, "trace");
        acceptAll();
        assertThat(relay.relayNext()).isTrue();
        jdbc.update("UPDATE dispatch_outbox SET assigned_sent_at=NULL");
        assertThat(relay.relayNext()).isTrue();
        assertThat(jdbc.queryForObject("SELECT sent_at IS NULL FROM dispatch_outbox", Boolean.class)).isTrue();
        assertThat(relay.relayNext()).isTrue();
        assertThat(jdbc.queryForObject("SELECT sent_at IS NOT NULL FROM dispatch_outbox", Boolean.class)).isTrue();
        try (var c = factory.createConnection(); var session = c.createSession();
             var commands = session.createConsumer(session.createQueue(Addresses.ROBOT_COMMANDS), "orderId='" + event.getOrderId() + "'")) {
            c.start(); assertThat(commands.receive(5000)).isNotNull(); assertThat(commands.receive(250)).isNull();
        }
    }

}
