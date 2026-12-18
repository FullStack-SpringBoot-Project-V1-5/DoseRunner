package tn.rnu.eniso.doserunner.dispatch;

import jakarta.jms.Session;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.dispatch.facade.DlqBoardFacade;
import tn.rnu.eniso.doserunner.dispatch.messaging.DlqManagementReader;

import static org.assertj.core.api.Assertions.*;

@Testcontainers
@Timeout(45)
class DlqManagementIT {
    @Container static final GenericContainer<?> BROKER = ArtemisTestBroker.create();

    private String url() {
        return "tcp://" + BROKER.getHost() + ":" + BROKER.getMappedPort(61616)
                + "?ha=true&reconnectAttempts=-1&initialConnectAttempts=0";
    }

    @Test void poisonCountMatchesNonDestructiveBrowseAcrossRepeatedPolls() throws Exception {
        var reader = new DlqManagementReader(url(), "c004", "c004-test-password");
        try (var factory = new ActiveMQConnectionFactory(url());
             var connection = factory.createConnection("c004", "c004-test-password")) {
            connection.start();
            try (var session = connection.createSession(true, Session.SESSION_TRANSACTED);
                 var control = connection.createSession();
                 var producer = session.createProducer(session.createQueue(Addresses.ROBOT_COMMANDS));
                 var consumer = session.createConsumer(session.createQueue(Addresses.ROBOT_COMMANDS))) {
                long before = reader.messageCount();
                producer.send(session.createTextMessage("synthetic poison " + UUID.randomUUID()));
                session.commit();
                for (int attempt = 1; attempt <= 3; attempt++) {
                    var poison = consumer.receive(8000);
                    assertThat(poison).isNotNull();
                    assertThat(poison.getIntProperty("JMSXDeliveryCount")).isEqualTo(attempt);
                    session.rollback();
                }
                FleetBoardIT.until(() -> {
                    try { return reader.messageCount() == before + 1; }
                    catch (Exception e) { throw new AssertionError(e); }
                });
                List<String> original = browse(control);
                assertThat(original).hasSize((int) before + 1);
                for (int poll = 0; poll < 3; poll++) assertThat(reader.messageCount()).isEqualTo(before + 1);
                assertThat(browse(control)).containsExactlyElementsOf(original);
                assertThat(((Number) ArtemisBrokerIT.management(control, "queue.DLQ", "deliveringCount")).longValue()).isZero();
                System.out.println("C022 poison: 3 rollbacks, count/browse stable, no DLQ deliveries");
            }
        } finally { reader.close(); }
    }

    private static List<String> browse(Session session) throws Exception {
        var values = new ArrayList<String>();
        try (var browser = session.createBrowser(session.createQueue(Addresses.DLQ))) {
            var messages = browser.getEnumeration();
            while (messages.hasMoreElements()) {
                var message = (jakarta.jms.Message) messages.nextElement();
                values.add(message.getJMSMessageID() + ":" + message.getIntProperty("JMSXDeliveryCount"));
                assertThat(message.getStringProperty("_AMQ_ORIG_QUEUE")).isEqualTo(Addresses.ROBOT_COMMANDS);
            }
        }
        return values;
    }

    @Test void deniedCredentialsAreNotReportedAsEmpty() {
        var reader = new DlqManagementReader(url(), "c004", "wrong");
        try {
            var board = new DlqBoardFacade(reader);
            board.refresh();
            assertThat(board.snapshot().status()).isEqualTo("Management access denied");
            assertThat(board.snapshot().count()).isNull();
        } finally { reader.close(); }
    }

    @Test void stalledBrokerHasBoundedQueryAndRecovers() throws Exception {
        var reader = new DlqManagementReader(url(), "c004", "c004-test-password");
        try {
            var board = new DlqBoardFacade(reader);
            board.refresh();
            assertThat(board.snapshot().status()).isEqualTo("Available");
            BROKER.getDockerClient().pauseContainerCmd(BROKER.getContainerId()).exec();
            try {
                long start = System.nanoTime();
                board.refresh();
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(8));
                assertThat(board.snapshot().count()).isNull();
                assertThat(board.snapshot().status()).isEqualTo("Broker or management unavailable");
            } finally { BROKER.getDockerClient().unpauseContainerCmd(BROKER.getContainerId()).exec(); }
            board.refresh();
            assertThat(board.snapshot().status()).isEqualTo("Available");
        } finally { reader.close(); }
    }
}
