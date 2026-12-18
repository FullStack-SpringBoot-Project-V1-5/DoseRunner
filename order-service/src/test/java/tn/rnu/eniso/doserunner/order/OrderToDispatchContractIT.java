package tn.rnu.eniso.doserunner.order;

import com.jayway.jsonpath.JsonPath;
import jakarta.jms.BytesMessage;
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
import org.springframework.test.web.servlet.MockMvc;
import tn.rnu.eniso.doserunner.contracts.events.OrderValidated;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;
import tn.rnu.eniso.doserunner.order.support.TestStock;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.nurse;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.pharmacist;

@SpringBootTest
@AutoConfigureMockMvc
class OrderToDispatchContractIT extends ContainersSupport {

    private static final String DISPATCH_QUEUE = Addresses.fqqn(Addresses.EVENTS, Addresses.QUEUE_DISPATCH_SERVICE);
    private static final long FIRST_MESSAGE_TIMEOUT_MS = 10_000;
    private static final long QUIET_PERIOD_MS = 2_000;
    private static final long DRAIN_TIMEOUT_MS = 200;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ConnectionFactory connectionFactory;

    @Autowired
    private AvroMessageCodec codec;

    @Autowired
    private JdbcTemplate jdbc;

    private Connection connection;
    private MessageConsumer dispatchQueueConsumer;

    @BeforeEach
    void consumeLikeDispatchService() throws Exception {
        connection = connectionFactory.createConnection();
        Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
        dispatchQueueConsumer = session.createConsumer(session.createQueue(DISPATCH_QUEUE));
        connection.start();
        drainLeftoversFromOtherTests();
    }

    @AfterEach
    void closeConsumer() throws Exception {
        connection.close();
    }

    @Test
    void dispatchQueueReceivesExactlyOneOrderValidatedAndNoOrderPlaced() throws Exception {
        String drug = new TestStock(jdbc).newDrug(true, 5);

        String created = mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON)
                        .header("x-request-id", "i3-place")
                        .with(nurse("u-nurse-i3"))
                        .content("""
                                {"patientRef":"P-I3","drugCode":"%s","qty":1,"ward":"CARDIO-2","room":"214"}
                                """.formatted(drug)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String orderId = JsonPath.read(created, "$.id");

        mvc.perform(post("/pharmacy/orders/{id}/validate", orderId)
                        .header("x-request-id", "i3-validate")
                        .with(pharmacist("u-pharma-i3")))
                .andExpect(status().isOk());

        List<Message> received = messagesForOrder(orderId);

        assertThat(received).hasSize(1);
        Message message = received.getFirst();
        assertThat(message).isInstanceOf(BytesMessage.class);
        assertThat(message.getStringProperty(MessageHeaders.EVENT_TYPE)).isEqualTo("OrderValidated");
        assertThat(message.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("i3-validate");
        assertThat(message.getStringProperty(MessageHeaders.ORDER_ID)).isEqualTo(orderId);

        byte[] body = bodyOf((BytesMessage) message);
        assertThat(AvroMessageCodec.fingerprint(body))
                .isEqualTo(AvroMessageCodec.fingerprint(OrderValidated.getClassSchema()));
        OrderValidated event = codec.decode(body, OrderValidated.class);
        assertThat(event.getOrderId()).isEqualTo(orderId);
        assertThat(isCanonicalUuid(event.getOrderId())).isTrue();
        assertThat(isCanonicalUuid(event.getEventId())).isTrue();
        assertThat(event.getPharmacistId()).isEqualTo("u-pharma-i3");
        assertThat(event.getOccurredAt()).isNotNull();
        assertThat(event.getDestination().getWard()).isEqualTo("CARDIO-2");
        assertThat(event.getDestination().getRoom()).isEqualTo("214");
        assertThat(event.getDestination().getPoint()).isNotNull();
        assertThat(event.getControlled()).isTrue();
    }

    private List<Message> messagesForOrder(String orderId) throws Exception {
        List<Message> matching = new ArrayList<>();
        long deadline = System.currentTimeMillis() + FIRST_MESSAGE_TIMEOUT_MS;
        while (matching.isEmpty() && System.currentTimeMillis() < deadline) {
            collectIfForOrder(dispatchQueueConsumer.receive(Math.max(1, deadline - System.currentTimeMillis())),
                    orderId, matching);
        }
        Message next;
        while ((next = dispatchQueueConsumer.receive(QUIET_PERIOD_MS)) != null) {
            collectIfForOrder(next, orderId, matching);
        }
        return matching;
    }

    private static void collectIfForOrder(Message message, String orderId, List<Message> matching) throws Exception {
        if (message != null && orderId.equals(message.getStringProperty(MessageHeaders.ORDER_ID))) {
            matching.add(message);
        }
    }

    private void drainLeftoversFromOtherTests() throws Exception {
        Message leftover = dispatchQueueConsumer.receive(DRAIN_TIMEOUT_MS);
        while (leftover != null) {
            leftover = dispatchQueueConsumer.receive(DRAIN_TIMEOUT_MS);
        }
    }

    private static byte[] bodyOf(BytesMessage message) throws Exception {
        message.reset();
        byte[] body = new byte[(int) message.getBodyLength()];
        message.readBytes(body);
        return body;
    }

    private static boolean isCanonicalUuid(String value) {
        return UUID.fromString(value).toString().equals(value);
    }
}
