package tn.rnu.eniso.doserunner.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tn.rnu.eniso.doserunner.order.facade.EtaView;
import tn.rnu.eniso.doserunner.order.facade.OrderFacade;
import tn.rnu.eniso.doserunner.order.facade.OrderView;
import tn.rnu.eniso.doserunner.order.facade.PlaceOrderCommand;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;
import tn.rnu.eniso.doserunner.order.support.TestStock;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.as;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.nurse;

@SpringBootTest(properties = {
        "doserunner.order.fleet.host=127.0.0.1",
        "doserunner.order.fleet.port=1",
        "doserunner.order.fleet.deadline=300ms",
        "doserunner.order.fleet.wait-in-open-state=60s"})
@AutoConfigureMockMvc
class OrderEtaIT extends ContainersSupport {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private OrderFacade orderFacade;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void withDispatchDownTheNurseGetsTheFallbackAndTheOpenBreakerIsExportedForPrometheus() throws Exception {
        UUID orderId = placedOrder();

        for (int call = 0; call < 2; call++) {
            mvc.perform(get("/orders/{id}/eta", orderId).with(nurse()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PLACED"))
                    .andExpect(jsonPath("$.source").value("UNAVAILABLE"))
                    .andExpect(jsonPath("$.etaSeconds").doesNotExist())
                    .andExpect(jsonPath("$.message").value(EtaView.DISPATCH_UNREACHABLE_MESSAGE));
        }

        mvc.perform(get("/actuator/circuitbreakers").with(as("ops-1", "OPERATOR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dispatch.state").value("OPEN"))
                .andExpect(jsonPath("$.dispatch.failedCalls").value(4));

        mvc.perform(get("/orders/{id}/eta", orderId).with(nurse()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(EtaView.DISPATCH_UNREACHABLE_MESSAGE));
        mvc.perform(get("/actuator/circuitbreakers").with(as("ops-1", "OPERATOR")))
                .andExpect(jsonPath("$.dispatch.notPermittedCalls").value(1));

        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "resilience4j_circuitbreaker_state{name=\"dispatch\",state=\"open\"} 1.0")))
                .andExpect(content().string(containsString(
                        "resilience4j_retry_calls_total{kind=\"failed_with_retry\",name=\"dispatch\"} 2.0")));
    }

    @Test
    void anAssignedOrderShowsTheRobotEtaWithoutCallingDispatch() throws Exception {
        UUID orderId = placedOrder();
        jdbc.update("UPDATE medication_order SET status = 'ASSIGNED', robot_id = 'R-05', mission_id = 'M-5', "
                + "eta_seconds = 33 WHERE id = ?", orderId);

        mvc.perform(get("/orders/{id}/eta", orderId).with(nurse()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("ASSIGNED_ROBOT"))
                .andExpect(jsonPath("$.etaSeconds").value(33))
                .andExpect(jsonPath("$.robotId").value("R-05"));
    }

    @Test
    void theEtaAndTheCircuitBreakerStateNeedAToken() throws Exception {
        UUID orderId = placedOrder();

        mvc.perform(get("/orders/{id}/eta", orderId)).andExpect(status().isUnauthorized());
        mvc.perform(get("/orders/{id}/eta", orderId).with(as("aud-1", "AUDITOR"))).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/circuitbreakers")).andExpect(status().isUnauthorized());
    }

    private UUID placedOrder() {
        String drug = new TestStock(jdbc).newDrug(false, 5);
        OrderView order = orderFacade.place(new PlaceOrderCommand("P-ETA", drug, 1, "CARDIO-2", "214"), "u-nurse");
        return order.id();
    }
}
