package tn.rnu.eniso.doserunner.order;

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
import tn.rnu.eniso.doserunner.contracts.events.DeliveryConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.PickupConfirmed;
import tn.rnu.eniso.doserunner.contracts.messaging.Addresses;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroJmsMessages;
import tn.rnu.eniso.doserunner.contracts.messaging.MessageHeaders;
import tn.rnu.eniso.doserunner.order.facade.OrderFacade;
import tn.rnu.eniso.doserunner.order.facade.OrderView;
import tn.rnu.eniso.doserunner.order.facade.PlaceOrderCommand;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;
import tn.rnu.eniso.doserunner.order.support.TestStock;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.nurse;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.pharmacist;

@SpringBootTest
@AutoConfigureMockMvc
class OrderHandoverIT extends ContainersSupport {

    private static final Duration RECEIVE_TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private OrderFacade orderFacade;

    @Autowired
    private ConnectionFactory connectionFactory;

    @Autowired
    private AvroJmsMessages messages;

    @Autowired
    private JdbcTemplate jdbc;

    private TestStock stock;
    private Connection connection;
    private MessageConsumer events;

    @BeforeEach
    void listenToEvents() throws Exception {
        stock = new TestStock(jdbc);
        connection = connectionFactory.createConnection();
        Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
        events = session.createConsumer(session.createTopic(Addresses.EVENTS));
        connection.start();
    }

    @AfterEach
    void stopListening() throws Exception {
        connection.close();
    }

    @Test
    void pharmacistHandsToTheRobotThenTheNurseReceivesAndBothHandoffsArePublished() throws Exception {
        String drug = stock.newDrug(true, 10);
        UUID orderId = assignedOrder(drug, "R-07");

        mvc.perform(post("/pharmacy/orders/{id}/pickup", orderId).with(pharmacist("u-pharma-hand"))
                        .header("x-request-id", "handover-pickup")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-07\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PICKED_UP"));
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(8);
        Message pickupMessage = nextEventFor(orderId, "PickupConfirmed");
        assertThat(pickupMessage.getStringProperty(MessageHeaders.TRACE_ID)).isEqualTo("handover-pickup");
        PickupConfirmed pickup = messages.fromMessage(pickupMessage, PickupConfirmed.class);
        assertThat(pickup.getRobotId()).isEqualTo("R-07");
        assertThat(pickup.getPharmacistId()).isEqualTo("u-pharma-hand");

        mvc.perform(post("/orders/{id}/delivery", orderId).with(nurse("u-nurse-hand"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-07\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.deliveredTo").value("u-nurse-hand"));
        DeliveryConfirmed delivery = messages.fromMessage(nextEventFor(orderId, "DeliveryConfirmed"),
                DeliveryConfirmed.class);
        assertThat(delivery.getNurseId()).isEqualTo("u-nurse-hand");
        assertThat(delivery.getRobotId()).isEqualTo("R-07");

        Thread.sleep(1_000);
        assertThat(processedEvents(orderId)).isEqualTo(2);
        assertThat(orderFacade.get(orderId).status().name()).isEqualTo("DELIVERED");
    }

    @Test
    void handoversFollowTheSagaOrderAndTheAssignedRobot() throws Exception {
        String drug = stock.newDrug(false, 10);
        UUID orderId = assignedOrder(drug, "R-08");

        mvc.perform(post("/orders/{id}/delivery", orderId).with(nurse())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-08\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
        mvc.perform(post("/pharmacy/orders/{id}/pickup", orderId).with(pharmacist())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-99\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/pharmacy/orders/{id}/pickup", orderId).with(pharmacist())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-08\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/pharmacy/orders/{id}/pickup", orderId).with(pharmacist())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-08\"}"))
                .andExpect(status().isConflict());
        assertThat(stock.reserved(drug)).isZero();
        assertThat(stock.available(drug)).isEqualTo(8);
    }

    @Test
    void onlyThePharmacistConfirmsPickupAndOnlyTheNurseConfirmsDelivery() throws Exception {
        UUID orderId = assignedOrder(stock.newDrug(false, 5), "R-09");

        mvc.perform(post("/pharmacy/orders/{id}/pickup", orderId).with(nurse())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-09\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/orders/{id}/delivery", orderId).with(pharmacist())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-09\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/orders/{id}/delivery", orderId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\"R-09\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/pharmacy/orders/{id}/pickup", orderId).with(pharmacist())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":\" \"}"))
                .andExpect(status().isBadRequest());
    }

    private UUID assignedOrder(String drug, String robotId) {
        OrderView placed = orderFacade.place(new PlaceOrderCommand("P-HAND", drug, 2, "CARDIO-2", "214"),
                "u-nurse");
        orderFacade.validate(placed.id(), "u-pharma");
        jdbc.update("UPDATE medication_order SET status = 'ASSIGNED', robot_id = ?, mission_id = ?, eta_seconds = 30 "
                + "WHERE id = ?", robotId, "M-" + placed.id(), placed.id());
        return placed.id();
    }

    private Message nextEventFor(UUID orderId, String eventType) throws Exception {
        Instant deadline = Instant.now().plus(RECEIVE_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            Message message = events.receive(Math.max(1, Duration.between(Instant.now(), deadline).toMillis()));
            if (message != null && orderId.toString().equals(message.getStringProperty(MessageHeaders.ORDER_ID))
                    && eventType.equals(message.getStringProperty(MessageHeaders.EVENT_TYPE))) {
                return message;
            }
        }
        throw new AssertionError("No " + eventType + " published for order " + orderId);
    }

    private int processedEvents(UUID orderId) {
        return jdbc.queryForObject("SELECT count(*) FROM processed_event WHERE order_id = ?", Integer.class, orderId);
    }
}
