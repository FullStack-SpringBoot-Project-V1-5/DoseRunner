package tn.rnu.eniso.doserunner.custody;

import jakarta.jms.BytesMessage;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.Session;
import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.testcontainers.activemq.ArtemisContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;
import tn.rnu.eniso.doserunner.contracts.common.GridPoint;
import tn.rnu.eniso.doserunner.contracts.common.Location;
import tn.rnu.eniso.doserunner.contracts.events.AbortReason;
import tn.rnu.eniso.doserunner.contracts.events.DeliveryConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecision;
import tn.rnu.eniso.doserunner.contracts.events.DispatchDecisionOutcome;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.OrderPlaced;
import tn.rnu.eniso.doserunner.contracts.events.PickupConfirmed;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.custody.facade.CustodyFacade;
import tn.rnu.eniso.doserunner.testsupport.TestJwtConfiguration;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {"custody.messaging.listener-enabled=true",
        "custody.signing.key-file=target/test-secrets/custody-messaging-ed25519.sk"})
@Import({PostgresTestcontainer.class, TestJwtConfiguration.class})
class CustodyMessagingIT {

    @ServiceConnection
    static final ArtemisContainer ARTEMIS = new ArtemisContainer("apache/activemq-artemis:2.44.0")
            .withCopyFileToContainer(MountableFile.forHostPath(System.getProperty("broker.configuration")),
                    "/var/lib/artemis-instance/etc-override/broker.xml")
            .withCopyFileToContainer(MountableFile.forHostPath(System.getProperty("broker.startup")),
                    "/opt/doserunner/start-broker.sh")
            .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/bash", "/opt/doserunner/start-broker.sh"))
            .withCommand("run")
            .waitingFor(Wait.forLogMessage(".*AMQ221007: Server is now active.*", 1))
            .withStartupTimeout(Duration.ofSeconds(90));

    static {
        ARTEMIS.start();
    }

    private static final AvroMessageCodec CODEC = AvroMessageCodec.forContracts();
    private static final Instant T0 = Instant.parse("2026-12-19T08:00:00Z");

    @Autowired ConnectionFactory connectionFactory;
    @Autowired CustodyFacade custody;
    @Autowired JdbcTemplate jdbc;

    @Test
    void sagaEventsBecomeAVerifiableSignedChainAndDuplicatesAddNoLink() {
        String order = UUID.randomUUID().toString();
        var pickup = PickupConfirmed.newBuilder().setEventId(UUID.randomUUID().toString())
                .setOccurredAt(T0.plusSeconds(60)).setOrderId(order).setRobotId("R-01").setPharmacistId("u-pharm")
                .build();

        send(placed(order));
        send(acceptedDecision(order));
        send(pickup);
        send(pickup);
        send(DeliveryConfirmed.newBuilder().setEventId(UUID.randomUUID().toString())
                .setOccurredAt(T0.plusSeconds(120)).setOrderId(order).setRobotId("R-01").setNurseId("u-nurse")
                .build());

        await(() -> custody.chain(order).size() == 4);
        assertThat(custody.chain(order)).extracting(link -> link.type())
                .containsExactly("ORDER_PLACED", "ROBOT_ASSIGNED", "PICKUP_CONFIRMED", "DELIVERY_CONFIRMED");
        send(pickup);
        String marker = UUID.randomUUID().toString();
        send(placed(marker));
        await(() -> custody.chain(marker).size() == 1);
        assertThat(custody.chain(order)).hasSize(4);
        var report = custody.verify(order);
        assertThat(report.valid()).isTrue();
        assertThat(report.links()).isEqualTo(4);
    }

    @Test
    void aMissionAbortIsSignedAsAnAbortLink() {
        String order = UUID.randomUUID().toString();
        send(placed(order));
        send(MissionAborted.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(T0.plusSeconds(30))
                .setOrderId(order).setRobotId("R-02").setMissionId(UUID.randomUUID().toString())
                .setReason(AbortReason.LOW_BATTERY).setDetail("battery 4%").build());

        await(() -> custody.chain(order).size() == 2);
        assertThat(custody.chain(order).get(1).type()).isEqualTo("MISSION_ABORTED");
        assertThat(custody.chain(order).get(1).robotId()).isEqualTo("R-02");
        assertThat(custody.verify(order).valid()).isTrue();
    }

    @Test
    void sqlTamperingByTheTableOwnerIsDetectedAtTheFirstModifiedLink() {
        String order = UUID.randomUUID().toString();
        send(placed(order));
        send(acceptedDecision(order));
        send(PickupConfirmed.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(T0.plusSeconds(60))
                .setOrderId(order).setRobotId("R-01").setPharmacistId("u-pharm").build());
        await(() -> custody.chain(order).size() == 3);

        jdbc.execute("ALTER TABLE custody_event DISABLE TRIGGER custody_event_no_update_delete");
        try {
            jdbc.update("UPDATE custody_event SET actor_id = 'u-attacker' WHERE order_id = ? AND seq = 2", order);
        } finally {
            jdbc.execute("ALTER TABLE custody_event ENABLE TRIGGER custody_event_no_update_delete");
        }

        var report = custody.verify(order);
        assertThat(report.valid()).isFalse();
        assertThat(report.brokenAtSeq()).isEqualTo(2L);
        assertThat(report.reason()).contains("signature");
    }

    private static OrderPlaced placed(String order) {
        return OrderPlaced.newBuilder().setEventId(UUID.randomUUID().toString()).setOccurredAt(T0).setOrderId(order)
                .setPatientRef("P-1").setDrugCode("MORPH-10").setQty(1).setControlled(true).setNurseId("u-nurse")
                .setWardLocation(Location.newBuilder().setWard("CARDIO-2").setRoom("214")
                        .setPoint(new GridPoint(12, 3)).build())
                .build();
    }

    private static DispatchDecision acceptedDecision(String order) {
        return DispatchDecision.newBuilder().setEventId(UUID.randomUUID().toString())
                .setOccurredAt(T0.plusSeconds(10).truncatedTo(ChronoUnit.MILLIS)).setOrderId(order)
                .setCausationEventId(UUID.randomUUID().toString()).setOutcome(DispatchDecisionOutcome.ACCEPTED)
                .setMissionId(UUID.randomUUID().toString()).setRobotId("R-01").build();
    }

    private void send(SpecificRecord event) {
        var template = new JmsTemplate(connectionFactory);
        template.setPubSubDomain(true);
        template.send(Addresses.EVENTS, (Session session) -> {
            BytesMessage message = session.createBytesMessage();
            message.writeBytes(CODEC.encode(event));
            message.setStringProperty(MessageHeaders.EVENT_TYPE, event.getSchema().getName());
            message.setStringProperty(MessageHeaders.ORDER_ID, event.get(event.getSchema().getField("orderId").pos())
                    .toString());
            message.setStringProperty(MessageHeaders.TRACE_ID, "trace-custody-it");
            return message;
        });
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("condition not met within 20 s");
            java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(50).toNanos());
        }
    }
}
