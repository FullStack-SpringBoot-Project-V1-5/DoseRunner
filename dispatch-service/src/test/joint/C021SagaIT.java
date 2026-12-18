package tn.rnu.eniso.doserunner.order;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.WebApplicationType;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import tn.rnu.eniso.doserunner.order.facade.*;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.support.*;
import tn.rnu.eniso.doserunner.contracts.events.*;
import tn.rnu.eniso.doserunner.contracts.messaging.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

/** Runs only in a disposable archive of Chbel's pinned source. */
@SpringBootTest
class C021SagaIT extends ContainersSupport {
    @Autowired OrderFacade orders;
    @Autowired JdbcTemplate orderDb;
    @Autowired DispatchArbitrationFacade arbitration;
    @Autowired AvroMessageCodec codec;
    @Autowired AvroJmsMessages messages;
    @Autowired jakarta.jms.ConnectionFactory factory;

    @Test void brokerPipelineAcceptsTwoReplacementsThenCompensatesExactlyOnce() throws Exception {
        verifyPipeline(false);
    }
    @Test void pickupAbortNeverReleasesAReplacementCommandOrRestoresConsumedStock() throws Exception {
        verifyPipeline(true);
    }
    private void verifyPipeline(boolean pickedUp) throws Exception {
        var root = Path.of(System.getProperty("c021.root"));
        var urls = new java.util.ArrayList<java.net.URL>();
        for (String module : java.util.List.of("dispatch-service", "dispatch-strategy-spi", "dispatch-strategy-v2"))
            urls.add(root.resolve(module + "/target/classes").toUri().toURL());
        var thread = Thread.currentThread(); var previous = thread.getContextClassLoader();
        try (var db = newPostgres(); var loader = new URLClassLoader(urls.toArray(java.net.URL[]::new), previous)) {
            db.start(); thread.setContextClassLoader(loader);
            var application = loader.loadClass("tn.rnu.eniso.doserunner.dispatch.DispatchServiceApplication");
            try (var dispatch = new SpringApplicationBuilder(application).resourceLoader(new DefaultResourceLoader(loader))
                .web(WebApplicationType.NONE).run(
                    "--spring.config.location=file:" + root.resolve("dispatch-service/src/main/resources/application.yml"),
                    "--spring.datasource.url=" + db.getJdbcUrl(), "--spring.datasource.username=" + db.getUsername(),
                    "--spring.datasource.password=" + db.getPassword(),
                    "--spring.flyway.locations=filesystem:" + root.resolve("dispatch-service/src/main/resources/db/migration"),
                    "--spring.artemis.broker-url=" + ARTEMIS.getBrokerUrl(),
                    "--spring.artemis.user=artemis", "--spring.artemis.password=artemis", "--dispatch.grpc.enabled=false")) {
                var fleetDb = dispatch.getBean(JdbcTemplate.class);
                var stock = new TestStock(orderDb); var drug = stock.newDrug(false, 10);
                var order = orders.place(new PlaceOrderCommand("P-C021-SYNTHETIC", drug, 2, "CARDIO-2", "214"), "u-nurse");
                orders.validate(order.id(), "u-pharma");
                try (var connection = factory.createConnection(); var session = connection.createSession();
                     var producer = session.createProducer(session.createTopic(Addresses.EVENTS))) {
                    for (int attempt = 0; attempt < (pickedUp ? 1 : 3); attempt++) {
                        final int expected = attempt + 1;
                        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                            assertThat(orderDb.queryForObject("SELECT count(*) FROM dispatch_race WHERE order_id = ? AND outcome='ACCEPTED'", Integer.class, order.id())).isEqualTo(expected);
                            assertThat(fleetDb.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE order_id = ? AND command_state='READY' AND sent_at IS NOT NULL", Integer.class, order.id())).isOne();
                        });
                        var assigned = codec.decode(fleetDb.queryForObject("SELECT assigned FROM dispatch_outbox WHERE order_id = ? ORDER BY id DESC LIMIT 1", byte[].class, order.id()), RobotAssigned.class);
                        if (pickedUp) {
                            var pickup = PickupConfirmed.newBuilder().setEventId(UUID.randomUUID().toString())
                                .setOccurredAt(java.time.Instant.now()).setOrderId(order.id().toString())
                                .setRobotId(assigned.getRobotId()).setPharmacistId("u-pharma").build();
                            var pickupMessage = messages.toMessage(session, pickup);
                            pickupMessage.setStringProperty(MessageHeaders.ORDER_ID, order.id().toString());
                            pickupMessage.setStringProperty(MessageHeaders.TRACE_ID, "c021-joint");
                            producer.send(pickupMessage);
                            await().atMost(Duration.ofSeconds(15)).until(() -> orders.get(order.id()).status() == OrderStatus.PICKED_UP);
                        }
                        var abort = MissionAborted.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(java.time.Instant.now())
                            .setOrderId(order.id().toString()).setMissionId(assigned.getMissionId()).setRobotId(assigned.getRobotId()).setReason(AbortReason.LOW_BATTERY).build();
                        for (int duplicate = 0; duplicate < 2; duplicate++) {
                            var message = messages.toMessage(session, abort);
                            message.setStringProperty(MessageHeaders.ORDER_ID, order.id().toString());
                            message.setStringProperty(MessageHeaders.TRACE_ID, "c021-joint"); producer.send(message);
                        }
                        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                            assertThat(fleetDb.queryForObject("SELECT status FROM missions WHERE id = ?", String.class, UUID.fromString(assigned.getMissionId()))).isEqualTo("ABORTED"));
                    }
                    await().atMost(Duration.ofSeconds(20)).until(() -> orders.get(order.id()).status() == OrderStatus.MANUAL_DELIVERY);
                    assertThat(stock.reserved(drug)).isZero(); assertThat(stock.available(drug)).isEqualTo(pickedUp ? 8 : 10);
                    if (pickedUp) {
                        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                            assertThat(fleetDb.queryForObject("SELECT pending FROM dispatch_recovery WHERE order_id = ?", Boolean.class, order.id())).isFalse();
                            assertThat(fleetDb.queryForObject("SELECT count(*) FROM missions WHERE status='ASSIGNED'", Integer.class)).isZero();
                        });
                        assertThat(fleetDb.queryForObject("SELECT count(*) FROM dispatch_outbox WHERE sent_at IS NOT NULL", Integer.class)).isOne();
                    }
                    assertThat(fleetDb.queryForObject("SELECT count(*) FROM missions", Integer.class)).isEqualTo(pickedUp ? 2 : 3);
                    assertThat(fleetDb.queryForObject("SELECT count(*) FROM robots WHERE status='OFFLINE'", Integer.class)).isEqualTo(pickedUp ? 1 : 3);
                }
            } finally { thread.setContextClassLoader(previous); }
        }
    }
}
