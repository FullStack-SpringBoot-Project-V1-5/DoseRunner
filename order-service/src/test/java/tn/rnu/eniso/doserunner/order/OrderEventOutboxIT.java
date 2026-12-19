package tn.rnu.eniso.doserunner.order;

import com.jayway.jsonpath.JsonPath;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.UncategorizedJmsException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import tn.rnu.eniso.doserunner.contracts.events.OrderPlaced;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.order.dao.OrderEventOutboxStore;
import tn.rnu.eniso.doserunner.order.facade.OrderEventPublicationFacade;
import tn.rnu.eniso.doserunner.order.facade.OrderEventRelay;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;
import tn.rnu.eniso.doserunner.order.support.TestStock;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.nurse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "doserunner.order.outbox.relay-enabled=false")
@AutoConfigureMockMvc
class OrderEventOutboxIT extends ContainersSupport {

    @Autowired MockMvc mvc;
    @Autowired ConnectionFactory connectionFactory;
    @Autowired AvroJmsMessages messages;
    @Autowired JdbcTemplate jdbc;
    @Autowired OrderEventRelay relay;
    @MockitoSpyBean OrderEventPublicationFacade publication;

    private Connection connection;
    private MessageConsumer consumer;

    @BeforeEach
    void subscribe() throws Exception {
        jdbc.update("UPDATE order_event_outbox SET sent_at = now() WHERE sent_at IS NULL");
        connection = connectionFactory.createConnection();
        Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
        consumer = session.createConsumer(session.createTopic(Addresses.EVENTS));
        connection.start();
    }

    @AfterEach
    void unsubscribe() throws Exception {
        connection.close();
    }

    @Test
    void anEventCommittedBeforeThePublisherRunsIsDeliveredLaterWithItsStableEventId() throws Exception {
        String orderId = placeOrder();

        assertThat(receiveFor(orderId, 1_500)).as("nothing leaves before the relay runs").isNull();
        UUID stored = jdbc.queryForObject("SELECT event_id FROM order_event_outbox WHERE order_id = ?::uuid",
                UUID.class, orderId);

        assertThat(relay.relayNext()).isEqualTo(OrderEventRelay.Result.SENT);

        Message message = receiveFor(orderId, 10_000);
        assertThat(message).isNotNull();
        assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("trace-outbox-1");
        assertThat(messages.fromMessage(message, OrderPlaced.class).getEventId()).isEqualTo(stored.toString());
        assertThat(pending(orderId)).isZero();
    }

    @Test
    void aBrokerFailureKeepsTheEventAndRecordsTheAttemptUntilARetrySucceeds() throws Exception {
        String orderId = placeOrder();
        doThrow(new UncategorizedJmsException("broker down")).when(publication)
                .publish(any(OrderEventOutboxStore.Pending.class));

        assertThat(relay.relayNext()).isEqualTo(OrderEventRelay.Result.FAILED);

        assertThat(pending(orderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT attempts FROM order_event_outbox WHERE order_id = ?::uuid",
                Integer.class, orderId)).isEqualTo(1);
        assertThat(receiveFor(orderId, 1_000)).isNull();

        doCallRealMethod().when(publication).publish(any(OrderEventOutboxStore.Pending.class));
        assertThat(relay.relayNext()).isEqualTo(OrderEventRelay.Result.SENT);
        assertThat(receiveFor(orderId, 10_000)).isNotNull();
        assertThat(pending(orderId)).isZero();
    }

    @Test
    void aRelayCrashAfterSendingButBeforeMarkingIsNotDeliveredTwice() throws Exception {
        String orderId = placeOrder();
        assertThat(relay.relayNext()).isEqualTo(OrderEventRelay.Result.SENT);
        assertThat(receiveFor(orderId, 10_000)).isNotNull();

        jdbc.update("UPDATE order_event_outbox SET sent_at = NULL WHERE order_id = ?::uuid", orderId);
        assertThat(relay.relayNext()).isEqualTo(OrderEventRelay.Result.SENT);

        assertThat(receiveFor(orderId, 1_500)).as("broker duplicate detection drops the replay").isNull();
        assertThat(pending(orderId)).isZero();
    }

    private String placeOrder() throws Exception {
        String drug = new TestStock(jdbc).newDrug(false, 5);
        String created = mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON)
                        .header("x-request-id", "trace-outbox-1")
                        .with(nurse("u-nurse-outbox"))
                        .content("""
                                {"patientRef":"P-OUTBOX","drugCode":"%s","qty":1,"ward":"ER"}
                                """.formatted(drug)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(created, "$.id");
    }

    private int pending(String orderId) {
        return jdbc.queryForObject("SELECT count(*) FROM order_event_outbox WHERE order_id = ?::uuid AND sent_at IS NULL",
                Integer.class, orderId);
    }

    private Message receiveFor(String orderId, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Message message = consumer.receive(Math.max(1, deadline - System.currentTimeMillis()));
            if (message != null && orderId.equals(message.getStringProperty(MessageHeaders.ORDER_ID))) {
                return message;
            }
        }
        return null;
    }
}
