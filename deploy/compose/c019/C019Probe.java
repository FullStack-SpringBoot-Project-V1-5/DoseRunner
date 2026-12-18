import jakarta.jms.*;
import java.nio.file.*;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.apache.activemq.artemis.jms.client.ActiveMQConnection;
import org.flywaydb.core.Flyway;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jms.connection.CachingConnectionFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.contracts.robot.*;
import tn.rnu.eniso.doserunner.dispatch.dao.DispatchMessageStore;
import tn.rnu.eniso.doserunner.dispatch.facade.OutboxRelay;
import tn.rnu.eniso.doserunner.dispatch.messaging.DispatchEventPublisher;
import tn.rnu.eniso.doserunner.order.dao.DispatchTimeoutStore;
import tn.rnu.eniso.doserunner.order.facade.*;
import tn.rnu.eniso.doserunner.order.messaging.DispatchTimeoutPublisher;

/** Standalone, assert-based integration probe; use the manual C019 runbook. */
public class C019Probe {
    static final int MISSION_CELLS = 90;
    static final Path EVIDENCE = Path.of("/evidence");
    static final AvroMessageCodec CODEC = AvroMessageCodec.forContracts();
    static final AvroJmsMessages MESSAGES = new AvroJmsMessages(CODEC);
    static final ObjectMapper JSON = new ObjectMapper();
    static final String TRACE = "c019-" + UUID.randomUUID();

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    static void log(String event, Object... values) throws Exception {
        var row = new LinkedHashMap<String, Object>();
        row.put("at", Instant.now().toString()); row.put("event", event);
        for (int i = 0; i < values.length; i += 2) row.put(values[i].toString(), values[i + 1]);
        System.out.println("C019 " + JSON.writeValueAsString(row));
    }
    static void await(BooleanSupplier condition, int seconds, String description) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        while (true) {
            check(System.nanoTime() < end, "Timed out: " + description);
            boolean ready = condition.getAsBoolean();
            check(System.nanoTime() < end, "Timed out: " + description);
            if (ready) return;
            TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(50), Math.max(0, end - System.nanoTime())));
        }
    }
    static void marker(String name) throws Exception { Files.writeString(EVIDENCE.resolve(name), Instant.now().toString()); }
    static void waitMarker(String name) throws Exception { await(() -> Files.exists(EVIDENCE.resolve(name)), 120, name); }
    static ActiveMQConnectionFactory factory() {
        var factory = new ActiveMQConnectionFactory(System.getenv("HA_URL"), System.getenv("ARTEMIS_USER"),
            System.getenv("ARTEMIS_PASSWORD"));
        check(factory.isHA() && factory.getReconnectAttempts() == -1 && factory.getInitialConnectAttempts() == 0,
            "HA enabled, unlimited reconnect, finite initial attempts required");
        return factory;
    }
    static MissionCommand command(String robot, int sequence, int cells) {
        var path = new ArrayList<GridPoint>();
        for (int x = 1; x <= cells; x++) path.add(new GridPoint(x, 0));
        return new MissionCommand(UUID.randomUUID().toString(), robot, UUID.randomUUID().toString(), sequence,
            path, "C1", Instant.ofEpochMilli(System.currentTimeMillis()));
    }
    static String send(Session session, MissionCommand command) throws Exception {
        return send(session, command, TRACE);
    }
    static String send(Session session, MissionCommand command, String trace) throws Exception {
        var message = MESSAGES.toMessage(session, command);
        message.setStringProperty("robotId", command.getRobotId());
        message.setStringProperty("JMSXGroupID", command.getRobotId());
        message.setStringProperty("orderId", command.getOrderId());
        message.setStringProperty("traceId", trace); message.setJMSCorrelationID(trace);
        // Intentionally omit broker duplicate ID: replay must reach the real simulator's guard.
        try (var producer = session.createProducer(session.createQueue(Addresses.ROBOT_COMMANDS))) {
            producer.send(message, DeliveryMode.PERSISTENT, 4, 0); session.commit();
        }
        log("COMMAND_COMMITTED", "mission", command.getMissionId(), "order", command.getOrderId(),
            "robot", command.getRobotId(), "seq", command.getSeq(), "jmsId", message.getJMSMessageID(), "trace", trace);
        return message.getJMSMessageID();
    }
    static void replay(Session session, MissionCommand command, String stage) throws Exception {
        String trace = TRACE + "-replay-" + stage;
        Instant sent = Instant.now();
        String id = send(session, command, trace);
        log("REPLAY_COMMITTED", "stage", stage, "mission", command.getMissionId(), "robot", command.getRobotId(),
            "seq", command.getSeq(), "trace", trace, "sentAt", sent.toString(), "jmsId", id);
    }
    static MessageConsumer consumer(Session session, String queue, String order) throws Exception {
        return session.createConsumer(session.createQueue(queue), "orderId='" + order + "'");
    }
    static byte[] body(Message raw) throws Exception {
        check(raw instanceof BytesMessage, "Avro BytesMessage required");
        var message = (BytesMessage) raw; message.reset(); byte[] bytes = new byte[(int) message.getBodyLength()];
        check(message.readBytes(bytes) == bytes.length, "Complete Avro body required"); return bytes;
    }
    static Message receive(MessageConsumer consumer, int seconds) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        check(System.nanoTime() < end, "Receive deadline expired");
        var raw = consumer.receive(seconds * 1000L);
        check(System.nanoTime() < end, "Message receive exceeded bound");
        check(raw != null, "Message missing within bound");
        check(raw.getJMSDeliveryMode() == DeliveryMode.PERSISTENT, "Persistent delivery required"); return raw;
    }
    static List<Integer> telemetry(MessageConsumer consumer, MissionCommand mission, int first, int last) throws Exception {
        var observed = new ArrayList<Integer>();
        long end = System.nanoTime() + Duration.ofSeconds(180).toNanos();
        int previous = first - 1;
        while (previous < last) {
            check(System.nanoTime() < end, "Telemetry recovery/destination timeout");
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
            check(remainingMs > 0, "Telemetry recovery/destination timeout");
            var raw = consumer.receive(Math.min(500, remainingMs));
            check(System.nanoTime() < end, "Telemetry recovery/destination timeout");
            if (raw == null) continue;
            var value = MESSAGES.fromMessage(raw, RobotTelemetry.class);
            check(raw.getJMSDeliveryMode() == DeliveryMode.PERSISTENT && TRACE.equals(raw.getStringProperty("traceId"))
                && TRACE.equals(raw.getJMSCorrelationID()) && mission.getRobotId().equals(value.getRobotId())
                && mission.getOrderId().equals(raw.getStringProperty("orderId")) && value.getY() == 0,
                "Telemetry identity/headers changed");
            check(value.getX() == previous || value.getX() == previous + 1, "Execution restarted or skipped a cell");
            check(value.getBattery() == 100 - value.getX() - (mission.getSeq() == 2 ? MISSION_CELLS : 0), "Battery reset");
            check(System.nanoTime() < end, "Telemetry recovery/destination timeout");
            observed.add(value.getX()); previous = value.getX();
            log("TELEMETRY", "mission", mission.getMissionId(), "order", mission.getOrderId(),
                "seq", mission.getSeq(), "x", value.getX(), "battery", value.getBattery(), "jmsId", raw.getJMSMessageID());
        }
        return observed;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions { }

    static class Worker implements AutoCloseable {
        final boolean timeout;
        final JdbcTemplate jdbc;
        final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        final ActiveMQConnectionFactory ha = factory();
        final CachingConnectionFactory cached = new CachingConnectionFactory(ha);
        final UUID order = UUID.randomUUID(), mission = UUID.randomUUID(), event = UUID.randomUUID();
        final Instant validated = Instant.ofEpochMilli(System.currentTimeMillis()), deadline = validated.plusSeconds(8);
        final byte[] bytes;
        final String table;
        Worker(boolean timeout) throws Exception {
            this.timeout = timeout; table = timeout ? "dispatch_timeout_outbox" : "dispatch_outbox";
            String schema = timeout ? "orders" : "fleet";
            var admin = new DriverManagerDataSource(System.getenv("JDBC_URL"), "c019", "c019-test");
            new JdbcTemplate(admin).execute("CREATE SCHEMA " + schema);
            var dataSource = new DriverManagerDataSource(System.getenv("JDBC_URL") + "?currentSchema=" + schema, "c019", "c019-test");
            jdbc = new JdbcTemplate(dataSource);
            Flyway.configure().dataSource(dataSource).locations("filesystem:/probe/" + schema + "/db/migration").load().migrate();
            cached.setReconnectOnException(false);
            context.register(Transactions.class);
            context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(dataSource));
            if (timeout) {
                jdbc.update("INSERT INTO medication_order(id,patient_ref,drug_code,qty,controlled,ward_code,status,nurse_id,created_at,updated_at) "
                    + "VALUES (?,'C019-SYNTHETIC','PARA-500',1,false,'ICU-1','VALIDATED','c019',now(),now())", order);
                var intent = new DispatchTimedOut(event.toString(), validated, order.toString());
                bytes = CODEC.encode(intent);
                var store = new DispatchTimeoutStore(jdbc);
                check(store.record(order, event, validated, deadline, TRACE, bytes), "Intent not recorded");
                context.registerBean(DispatchTimeoutStore.class, () -> store);
                context.registerBean(DispatchTimeoutPublisher.class, () -> new DispatchTimeoutPublisher(cached, Clock.systemUTC()));
                context.register(DispatchTimeoutPublicationFacade.class, DispatchTimeoutRelay.class);
            } else {
                var command = new MissionCommand(mission.toString(), "C019-OUTBOX", order.toString(), 1,
                    List.of(new GridPoint(1, 0)), "C1", validated);
                var assigned = new RobotAssigned(event.toString(), validated, order.toString(), "C019-OUTBOX",
                    mission.toString(), 1, command.getWaypoints());
                bytes = CODEC.encode(command);
                jdbc.update("INSERT INTO robots(id,x,y,battery,status) VALUES ('C019-OUTBOX',0,0,100,'BUSY')");
                jdbc.update("INSERT INTO missions(id,order_id,robot_id,status) VALUES (?,?,'C019-OUTBOX','ASSIGNED')", mission, order);
                var store = new DispatchMessageStore(jdbc);
                store.stage(mission, order, "C019-OUTBOX", 1, TRACE, event, CODEC.encode(assigned), bytes);
                var template = new JmsTemplate(cached); template.setSessionTransacted(true);
                context.registerBean(DispatchMessageStore.class, () -> store);
                context.registerBean(DispatchEventPublisher.class, () -> new DispatchEventPublisher(template, CODEC, MESSAGES));
                context.register(OutboxRelay.class);
            }
            context.refresh();
            try (var connection = cached.createConnection(); var session = connection.createSession(true, Session.SESSION_TRANSACTED)) {
                session.commit();
            }
            if (!timeout) {
                var store = context.getBean(DispatchMessageStore.class);
                check(context.getBean(OutboxRelay.class).relayNext(), "Assignment offer not published");
                check(!context.getBean(OutboxRelay.class).relayNext(), "Unaccepted command escaped gate");
                UUID decision = UUID.randomUUID();
                new org.springframework.transaction.support.TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                    .executeWithoutResult(status -> {
                        store.lock();
                        store.recordOutcome(order, new DispatchMessageStore.Outcome("ACCEPTED", decision, event,
                            mission, "C019-OUTBOX", null));
                        store.accept(order, decision);
                    });
                log("SYNTHETIC_ACCEPTANCE_STAGED", "order", order.toString(), "mission", mission.toString(),
                    "assignmentEvent", event.toString(), "decision", decision.toString(),
                    "scope", "durable fixture acceptance; not a joint order-service saga proof");
            }
            log("OUTBOX_STAGED", "kind", schema, "order", order.toString(), "mission", mission.toString(),
                "eventId", event.toString(), "deadline", deadline.toString(), "payloadSha256", hash(bytes));
        }
        boolean relay() { return timeout ? context.getBean(DispatchTimeoutRelay.class).relayNext() : context.getBean(OutboxRelay.class).relayNext(); }
        boolean pending() { return jdbc.queryForObject("SELECT sent_at IS NULL FROM " + table, Boolean.class); }
        void unchanged() {
            check(Arrays.equals(bytes, jdbc.queryForObject("SELECT " + (timeout ? "payload" : "command") + " FROM " + table, byte[].class)), "Outbox bytes changed");
            if (timeout) check(jdbc.queryForObject("SELECT event_id::text FROM " + table, String.class).equals(event.toString())
                && jdbc.queryForObject("SELECT deadline FROM " + table, java.sql.Timestamp.class).toInstant().equals(deadline), "Timeout identity/deadline changed");
            else check(jdbc.queryForObject("SELECT mission_id::text FROM " + table, String.class).equals(mission.toString())
                && jdbc.queryForObject("SELECT command_seq FROM " + table, Integer.class) == 1, "Command identity/sequence changed");
        }
        void locked() throws Exception {
            await(() -> jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() "
                + "AND state='idle in transaction' AND query LIKE ?", Integer.class, "%FROM " + table + "%") > 0, 15, table + " lock");
            long started = System.nanoTime(); Thread.sleep(2500);
            String lock = timeout ? "SELECT order_id FROM dispatch_timeout_outbox FOR UPDATE" : "SELECT id FROM dispatch_message_lock WHERE id=1 FOR UPDATE";
            try (var c = jdbc.getDataSource().getConnection(); var statement = c.createStatement()) {
                c.setAutoCommit(false); statement.execute("SET LOCAL lock_timeout='500ms'");
                try { statement.executeQuery(lock); throw new AssertionError("Competing transaction should block"); }
                catch (SQLException expected) { check("55P03".equals(expected.getSQLState()), "Expected PostgreSQL lock timeout"); }
                finally { c.rollback(); }
            }
            if (timeout) check(!relay(), "SKIP LOCKED must leave held row alone");
            log("DB_LOCK_HELD", "kind", table, "lowerBoundMs", Duration.ofNanos(System.nanoTime() - started).toMillis(),
                "competingLockTimeoutMs", 500, "pending", pending(), "activity", jdbc.queryForList(
                "SELECT pid,state,query,xact_start::text FROM pg_stat_activity WHERE datname=current_database() AND state='idle in transaction'"));
        }
        void recover(Future<Boolean> publication) throws Exception {
            try { check(publication.get(90, TimeUnit.SECONDS), "Relay did not publish"); }
            catch (ExecutionException uncertain) {
                check(uncertain.getCause() instanceof RuntimeException && pending(), "Unexpected transaction failure");
                log("UNCERTAIN_PUBLICATION", "kind", table, "exception", uncertain.getCause().toString(), "pending", true);
            }
            unchanged(); if (pending()) check(relay(), "Pending outbox did not recover");
            check(!pending(), "Outbox not marked sent");
            try (var c = jdbc.getDataSource().getConnection(); var statement = c.createStatement()) {
                c.setAutoCommit(false); statement.execute("SET LOCAL lock_timeout='500ms'");
                statement.executeQuery(timeout ? "SELECT order_id FROM dispatch_timeout_outbox FOR UPDATE" : "SELECT id FROM dispatch_message_lock WHERE id=1 FOR UPDATE");
                c.rollback();
            }
            log("DB_LOCK_RECOVERED", "kind", table, "pending", false, "rows", jdbc.queryForList(
                "SELECT order_id::text,sent_at::text," + (timeout ? "event_id::text,deadline::text" : "mission_id::text,command_seq") + " FROM " + table));
        }
        @Override public void close() { context.close(); cached.destroy(); ha.close(); }
    }
    static String hash(byte[] value) throws Exception { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value)); }

    public static void main(String[] args) throws Exception {
        try (var connectionFactory = factory(); var connection = connectionFactory.createConnection();
             var producer = connection.createSession(true, Session.SESSION_TRANSACTED);
             var observer = connection.createSession(); var pendingSession = connection.createSession(true, Session.SESSION_TRANSACTED);
             var dispatch = new Worker(false); var timeout = new Worker(true);
             var executor = Executors.newFixedThreadPool(2)) {
            connection.start();
            var reconnected = new java.util.concurrent.atomic.AtomicBoolean();
            ((ActiveMQConnection) connection).setFailoverListener(event -> {
                try { log("CLIENT_FAILOVER", "type", event.toString(), "connectionId", ((ActiveMQConnection) connection).getUID().toString()); }
                catch (Exception failure) { throw new java.lang.IllegalStateException(failure); }
                if (event.toString().equals("FAILOVER_COMPLETED")) reconnected.set(true);
            });
            log("CLIENT_ESTABLISHED", "client", connectionFactory.getClass().getProtectionDomain().getCodeSource().getLocation().toString(),
                "java", System.getProperty("java.runtime.version"), "pid", ProcessHandle.current().pid(), "trace", TRACE,
                "connectionId", ((ActiveMQConnection) connection).getUID().toString());
            var pending = command("C019-PENDING", 1, 1); String pendingId = send(producer, pending);
            try (var browser = observer.createBrowser(observer.createQueue(Addresses.ROBOT_COMMANDS), "orderId='" + pending.getOrderId() + "'")) {
                var queued = (Message) browser.getEnumeration().nextElement();
                check(queued.getJMSMessageID().equals(pendingId) && Arrays.equals(body(queued), CODEC.encode(pending)), "Pending command not browsable");
                log("PENDING_BEFORE_FAILURE", "jmsId", pendingId, "mission", pending.getMissionId(), "payloadSha256", hash(CODEC.encode(pending)));
            }
            waitMarker("robot-ready");
            var mission = command("R-01", 1, MISSION_CELLS); var next = command("R-01", 2, 3);
            try (var updates = consumer(observer, "robot.telemetry::dispatch-service.telemetry", mission.getOrderId());
                 var nextUpdates = consumer(observer, "robot.telemetry::dispatch-service.telemetry", next.getOrderId());
                 var outboxCommand = consumer(observer, Addresses.ROBOT_COMMANDS, dispatch.order.toString());
                 var outboxAssigned = consumer(observer, "doserunner.events::order-service", dispatch.order.toString());
                 var timeoutEvent = consumer(observer, "doserunner.events::order-service", timeout.order.toString())) {
                send(producer, mission); telemetry(updates, mission, 1, 2); replay(producer, mission, "active-before-failure");
                marker("mission-active"); waitMarker("primary-paused");
                var first = executor.submit(dispatch::relay); var second = executor.submit(timeout::relay);
                dispatch.locked(); timeout.locked();
                check(dispatch.pending() && timeout.pending(), "Unavailable broker must not mark an unconfirmed publication sent");
                marker("locks-held"); waitMarker("backup-active");
                await(reconnected::get, 90, "existing client automatic failover");
                try (var survived = consumer(pendingSession, Addresses.ROBOT_COMMANDS, pending.getOrderId())) {
                    var raw = receive(survived, 30);
                    check(raw.getJMSMessageID().equals(pendingId) && Arrays.equals(body(raw), CODEC.encode(pending)), "Pending command changed/lost");
                    pendingSession.commit();
                    log("PENDING_SURVIVED", "jmsId", raw.getJMSMessageID(), "mission", pending.getMissionId(), "payloadSha256", hash(CODEC.encode(pending)));
                }
                replay(producer, mission, "active-after-failover");
                dispatch.recover(first); timeout.recover(second);
                telemetry(updates, mission, 3, MISSION_CELLS);
                var rawCommand = receive(outboxCommand, 10); check(Arrays.equals(body(rawCommand), dispatch.bytes), "C005 command changed");
                var rawAssigned = receive(outboxAssigned, 10); var assigned = MESSAGES.fromMessage(rawAssigned, RobotAssigned.class);
                check(assigned.getMissionId().equals(dispatch.mission.toString()) && assigned.getEventId().equals(dispatch.event.toString())
                    && assigned.getOrderId().equals(dispatch.order.toString()), "C005 assignment/command identity changed");
                var rawTimeout = receive(timeoutEvent, 15); check(Arrays.equals(body(rawTimeout), timeout.bytes), "C014 event changed");
                check(System.currentTimeMillis() >= timeout.deadline.toEpochMilli(), "C014 delivered before original deadline");
                for (var raw : List.of(rawCommand, rawAssigned, rawTimeout)) log("OUTBOX_DELIVERED", "jmsId", raw.getJMSMessageID(),
                    "order", raw.getStringProperty("orderId"), "duplicateId", raw.getStringProperty("_AMQ_DUPL_ID"), "payloadSha256", hash(body(raw)));
                for (var worker : List.of(dispatch, timeout)) {
                    // Simulate only the documented broker-commit/DB-marker-loss window, not a second broker fault.
                    worker.jdbc.update("UPDATE " + worker.table + " SET sent_at=NULL");
                    check(worker.relay(), "Replay did not settle"); worker.unchanged(); check(!worker.pending(), "Replay remained pending");
                }
                check(outboxCommand.receive(1500) == null && outboxAssigned.receive(1500) == null && timeoutEvent.receive(1500) == null,
                    "Stable IDs should suppress outbox replay while duplicate cache is retained");
                log("OUTBOX_REPLAY_RECOVERED", "scope", "simulated DB marker loss; finite broker duplicate cache");
                replay(producer, mission, "completed");
                check(updates.receive(1500) == null, "Completed duplicate restarted execution");
                send(producer, next); telemetry(nextUpdates, next, 1, 3);
                log("ALL_SCENARIOS_PASSED", "activeMission", mission.getMissionId(), "nextMission", next.getMissionId(),
                    "pid", ProcessHandle.current().pid(), "lastSeq", 2, "destination", "3,0", "battery", 100 - MISSION_CELLS - 3);
            }
        }
    }
}
