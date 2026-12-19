package tn.rnu.eniso.doserunner.order;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.DeliveryMode;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.activemq.ArtemisContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeaders;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.events.OrderValidated;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import tn.rnu.eniso.doserunner.order.dao.DispatchTimeoutStore;
import tn.rnu.eniso.doserunner.order.facade.*;
import tn.rnu.eniso.doserunner.order.messaging.DispatchTimeoutPublisher;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;
import tn.rnu.eniso.doserunner.order.support.TestStock;
import tn.rnu.eniso.doserunner.testsupport.TestJwtConfiguration;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = OrderServiceApplication.class, properties = {"doserunner.order.dispatch-timeout.delay=PT3S",
        "doserunner.order.dispatch-timeout.relay-enabled=false"})
@Import(TestJwtConfiguration.class)
class DispatchTimeoutIT {
    // Separate from other order tests: their cached application contexts run the production relay.
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16");
    @ServiceConnection
    static final ArtemisContainer ARTEMIS = ContainersSupport.newBrokerWithDeployedConfiguration();
    static { POSTGRES.start(); ARTEMIS.start(); }

    @Autowired OrderFacade orders;
    @Autowired DispatchTimeoutIntentFacade intents;
    @Autowired DispatchTimeoutRelay relay;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired ConnectionFactory connectionFactory;
    @Autowired AvroJmsMessages messages;
    @Autowired AvroMessageCodec codec;
    @Autowired DataSource dataSource;
    @MockitoSpyBean DispatchTimeoutPublisher publisher;
    @MockitoSpyBean DispatchTimeoutStore store;

    @AfterEach
    void cleanup() {
        MDC.clear();
        reset(publisher, store);
        jdbc.update("DELETE FROM dispatch_timeout_outbox");
    }

    @Test
    void validationSchedulesPersistentAvroWithoutWaitingForAnyRobotOrSaga() throws Exception {
        UUID orderId = place();
        try (var subscription = subscribe(orderId, null)) {
            MDC.put(TraceHeaders.MDC_TRACE_ID, "trace-C014");
            orders.validate(orderId, "test-pharmacist");
            Message immediate = subscription.consumer.receive(5_000);
            OrderValidated validated = messages.fromMessage(immediate, OrderValidated.class);
            Instant deadline = deadline(orderId);
            assertThat(Duration.between(validated.getOccurredAt(), deadline)).isEqualTo(Duration.ofSeconds(3));
            assertThat(immediate.getJMSDeliveryTime()).isLessThan(deadline.toEpochMilli());
            assertThat(relay.relayNext()).isTrue();

            long beforeDeadline = deadline.toEpochMilli() - System.currentTimeMillis() - 100;
            assertThat(beforeDeadline).isPositive();
            assertThat(subscription.consumer.receive(beforeDeadline)).isNull();
            Message delivered = subscription.consumer.receive(5_000);
            assertThat(delivered).isNotNull();
            assertThat(Instant.now()).isAfterOrEqualTo(deadline);
            DispatchTimedOut event = messages.fromMessage(delivered, DispatchTimedOut.class);
            assertThat(event.getOrderId()).isEqualTo(orderId.toString());
            assertThat(event.getOccurredAt()).isEqualTo(deadline);
            assertThat(event.getEventId()).isEqualTo(jdbc.queryForObject(
                    "SELECT event_id::text FROM dispatch_timeout_outbox WHERE order_id = ?", String.class, orderId));
            assertThat(delivered.getJMSDeliveryMode()).isEqualTo(DeliveryMode.PERSISTENT);
            assertThat(delivered.getJMSDeliveryTime()).isGreaterThanOrEqualTo(deadline.toEpochMilli() - 1);
            assertThat(delivered.getStringProperty(MessageHeaders.EVENT_TYPE)).isEqualTo("DispatchTimedOut");
            assertThat(delivered.getStringProperty(MessageHeaders.ORDER_ID)).isEqualTo(orderId.toString());
            assertThat(delivered.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("trace-C014");
            assertThat(delivered.getJMSCorrelationID()).isEqualTo("trace-C014");
            assertThat(relay.relayNext()).isFalse();
        }
    }

    @Test
    void rollbackRemovesBothValidationAndItsIntentAndPublishesNothing() throws Exception {
        UUID orderId = place();
        try (var subscription = subscribe(orderId, null)) {
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                orders.validate(orderId, "test-pharmacist");
                assertThat(count(orderId)).isEqualTo(1);
                tx.setRollbackOnly();
            });
            assertThat(count(orderId)).isZero();
            assertThat(orders.get(orderId).status().name()).isEqualTo("PLACED");
            assertThat(relay.relayNext()).isFalse();
            assertThat(subscription.consumer.receive(300)).isNull();
        }
    }

    @Test
    void intentFailureRollsBackOrderValidation() {
        UUID orderId = place();
        jdbc.execute("CREATE FUNCTION c014_reject_timeout() RETURNS trigger LANGUAGE plpgsql AS $$ "
                + "BEGIN RAISE EXCEPTION 'synthetic timeout write failure'; END $$");
        jdbc.execute("CREATE TRIGGER c014_reject_timeout BEFORE INSERT ON dispatch_timeout_outbox "
                + "FOR EACH ROW EXECUTE FUNCTION c014_reject_timeout()");
        try {
            assertThatThrownBy(() -> orders.validate(orderId, "test-pharmacist"))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        } finally {
            jdbc.execute("DROP TRIGGER c014_reject_timeout ON dispatch_timeout_outbox");
            jdbc.execute("DROP FUNCTION c014_reject_timeout()");
        }
        assertThat(orders.get(orderId).status().name()).isEqualTo("PLACED");
        assertThat(count(orderId)).isZero();
    }

    @Test
    void duplicateAndConcurrentProducerReplayKeepsOneIdentityDeadlineAndTrace() throws Exception {
        UUID orderId = validated();
        byte[] first = payload(orderId);
        Instant occurredAt = deadline(orderId).minusSeconds(3);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var tasks = java.util.stream.IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> {
                new TransactionTemplate(transactionManager).executeWithoutResult(tx -> intents.record(orderId, occurredAt));
            })).toList();
            for (var task : tasks) { task.get(); }
        }
        assertThat(count(orderId)).isEqualTo(1);
        assertThat(payload(orderId)).isEqualTo(first);
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(
                tx -> intents.record(orderId, occurredAt.plusSeconds(1))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(payload(orderId)).isEqualTo(first);
        assertThatThrownBy(() -> intents.record(orderId, occurredAt))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test
    void failedPublicationLeavesPendingBytesAndRetryPublishesTheSameEvent() throws Exception {
        UUID orderId = validated();
        byte[] first = payload(orderId);
        makeOverdue(orderId);
        try (var subscription = subscribe(orderId, "DispatchTimedOut");
             var wrongCredentials = new org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory(
                     "tcp://" + ARTEMIS.getHost() + ":" + ARTEMIS.getMappedPort(61616), "wrong-user", "wrong-password")) {
            var failing = new DispatchTimeoutPublisher(wrongCredentials, Clock.systemUTC());
            doAnswer(call -> {
                failing.publish(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                        call.getArgument(3), call.getArgument(4));
                return null;
            }).doCallRealMethod().when(publisher).publish(any(), any(), any(), anyString(), any());
            assertThatThrownBy(relay::relayNext).isInstanceOf(org.springframework.jms.JmsException.class);
            assertThat(sent(orderId)).isFalse();
            assertThat(subscription.consumer.receive(200)).isNull();
            assertThat(relay.relayNext()).isTrue();
            assertThat(sent(orderId)).isTrue();
            assertThat(messages.fromMessage(subscription.consumer.receive(5_000), DispatchTimedOut.class))
                    .isEqualTo(codec.decode(first, DispatchTimedOut.class));
        }
    }

    @Test
    void crashAfterBrokerCommitBeforeDatabaseCommitRetriesWithoutAnotherBrokerMessage() throws Exception {
        UUID orderId = validated();
        makeOverdue(orderId);
        try (var subscription = subscribe(orderId, "DispatchTimedOut")) {
            doThrow(new IllegalStateException("crash after JMS commit")).doCallRealMethod()
                    .when(store).markSent(jdbc.queryForObject(
                            "SELECT event_id FROM dispatch_timeout_outbox WHERE order_id = ?", UUID.class, orderId));
            assertThatThrownBy(relay::relayNext).hasMessageContaining("crash after JMS commit");
            assertThat(sent(orderId)).isFalse();
            Message first = subscription.consumer.receive(5_000);
            assertThat(first).isNotNull();
            assertThat(relay.relayNext()).isTrue();
            assertThat(sent(orderId)).isTrue();
            assertThat(subscription.consumer.receive(400)).isNull();
        }
    }

    @Test
    void restartedRelayRecoversAnOverdueIntentFromPostgres() throws Exception {
        UUID orderId = validated();
        makeOverdue(orderId);
        try (var firstWorker = worker()) {
            assertThat(firstWorker.getBean(DispatchTimeoutRelay.class)).isNotNull();
            assertThat(sent(orderId)).isFalse();
        }
        try (var subscription = subscribe(orderId, "DispatchTimedOut"); var restartedWorker = worker(true)) {
            long started = System.nanoTime();
            assertThat(subscription.consumer.receive(2_000)).isNotNull();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(sent(orderId)).isTrue());
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        }
    }

    @Test
    void concurrentRelaysPublishOnePendingIntentOnce() throws Exception {
        UUID orderId = validated();
        makeOverdue(orderId);
        try (var subscription = subscribe(orderId, "DispatchTimedOut"); var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(relay::relayNext);
            var second = pool.submit(relay::relayNext);
            assertThat(java.util.List.of(first.get(), second.get())).containsExactlyInAnyOrder(true, false);
            assertThat(subscription.consumer.receive(5_000)).isNotNull();
            assertThat(subscription.consumer.receive(300)).isNull();
        }
    }

    private UUID place() {
        String drug = new TestStock(jdbc).newDrug(false, 2);
        UUID id = orders.place(new PlaceOrderCommand("C014-SYNTHETIC", drug, 1, "ER", null), "test-nurse").id();
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject(
                "SELECT count(*) FROM order_event_outbox WHERE order_id = ? AND sent_at IS NULL", Integer.class, id) == 0);
        return id;
    }

    private UUID validated() {
        UUID id = place();
        orders.validate(id, "test-pharmacist");
        return id;
    }

    private int count(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM dispatch_timeout_outbox WHERE order_id = ?", Integer.class, id);
    }

    private Instant deadline(UUID id) {
        return jdbc.queryForObject("SELECT deadline FROM dispatch_timeout_outbox WHERE order_id = ?", Timestamp.class, id).toInstant();
    }

    private byte[] payload(UUID id) {
        return jdbc.queryForObject("SELECT payload FROM dispatch_timeout_outbox WHERE order_id = ?", byte[].class, id);
    }

    private boolean sent(UUID id) {
        return jdbc.queryForObject("SELECT sent_at IS NOT NULL FROM dispatch_timeout_outbox WHERE order_id = ?", Boolean.class, id);
    }

    private void makeOverdue(UUID id) throws InterruptedException {
        Thread.sleep(Math.max(0, deadline(id).toEpochMilli() - System.currentTimeMillis() + 100));
    }

    private Subscription subscribe(UUID id, String type) throws Exception {
        Connection connection = connectionFactory.createConnection();
        Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
        String selector = "orderId = '" + id + "'" + (type == null ? "" : " AND eventType = '" + type + "'");
        MessageConsumer consumer = session.createConsumer(session.createTopic(Addresses.EVENTS), selector);
        connection.start();
        return new Subscription(connection, consumer);
    }

    private AnnotationConfigApplicationContext worker() {
        return worker(false);
    }

    private AnnotationConfigApplicationContext worker(boolean scheduled) {
        var context = new AnnotationConfigApplicationContext();
        context.register(WorkerTransactions.class);
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(dataSource));
        context.registerBean(DispatchTimeoutStore.class, () -> new DispatchTimeoutStore(jdbc));
        context.registerBean(DispatchTimeoutPublisher.class, () -> new DispatchTimeoutPublisher(connectionFactory, Clock.systemUTC()));
        context.register(DispatchTimeoutPublicationFacade.class, DispatchTimeoutRelay.class);
        if (scheduled) { context.register(tn.rnu.eniso.doserunner.order.pres.DispatchTimeoutSchedule.class); }
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class WorkerTransactions { }

    private record Subscription(Connection connection, MessageConsumer consumer) implements AutoCloseable {
        @Override public void close() throws JMSException { connection.close(); }
    }
}
