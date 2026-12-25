package tn.rnu.eniso.doserunner.order;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;
import tn.rnu.eniso.doserunner.order.support.TestStock;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.nurse;

@SpringBootTest
@AutoConfigureMockMvc
class OrderIdempotencyIT extends ContainersSupport {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    private TestStock stock;

    @BeforeEach
    void setUp() {
        stock = new TestStock(jdbc);
    }

    @Test
    void theSameKeyTwiceReturnsTheFirstOrderWithoutReservingOrPublishingAgain() throws Exception {
        String drug = stock.newDrug(false, 10);
        String key = UUID.randomUUID().toString();

        MvcResult first = mvc.perform(place("u-idem-1", key, orderJson(drug, 2)))
                .andExpect(status().isCreated()).andReturn();
        String orderId = idOf(first);
        mvc.perform(place("u-idem-1", key, orderJson(drug, 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId))
                .andExpect(jsonPath("$.status").value("PLACED"));

        assertThat(stock.orderCount(drug)).isEqualTo(1);
        assertThat(stock.reserved(drug)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_event_outbox WHERE order_id = ?::uuid",
                Integer.class, orderId)).isEqualTo(1);
    }

    @Test
    void theSameKeyWithAnotherOrderIsAConflictAndChangesNothing() throws Exception {
        String drug = stock.newDrug(false, 10);
        String key = UUID.randomUUID().toString();
        mvc.perform(place("u-idem-2", key, orderJson(drug, 2))).andExpect(status().isCreated());

        mvc.perform(place("u-idem-2", key, orderJson(drug, 3)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        assertThat(stock.orderCount(drug)).isEqualTo(1);
        assertThat(stock.reserved(drug)).isEqualTo(2);
    }

    @Test
    void aKeyBelongsToOneNurseAndOrdersWithoutAKeyAreNeverMerged() throws Exception {
        String drug = stock.newDrug(false, 10);
        String key = UUID.randomUUID().toString();

        mvc.perform(place("u-idem-3", key, orderJson(drug, 1))).andExpect(status().isCreated());
        mvc.perform(place("u-idem-4", key, orderJson(drug, 1))).andExpect(status().isCreated());
        mvc.perform(post("/orders").with(nurse("u-idem-3")).contentType(MediaType.APPLICATION_JSON)
                .content(orderJson(drug, 1))).andExpect(status().isCreated());
        mvc.perform(post("/orders").with(nurse("u-idem-3")).contentType(MediaType.APPLICATION_JSON)
                .content(orderJson(drug, 1))).andExpect(status().isCreated());

        assertThat(stock.orderCount(drug)).isEqualTo(4);
        mvc.perform(place("u-idem-3", "  ", orderJson(drug, 1))).andExpect(status().isBadRequest());
    }

    @Test
    void aDoubleClickArrivingTwiceAtTheSameMomentCreatesOneOrder() throws Exception {
        String drug = stock.newDrug(false, 20);
        String key = UUID.randomUUID().toString();
        int clicks = 6;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(clicks);
        try {
            List<Future<MvcResult>> results = new ArrayList<>();
            for (int click = 0; click < clicks; click++) {
                Callable<MvcResult> request = () -> {
                    start.await();
                    return mvc.perform(place("u-idem-5", key, orderJson(drug, 2))).andReturn();
                };
                results.add(pool.submit(request));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            List<String> ids = new ArrayList<>();
            for (Future<MvcResult> result : results) {
                MvcResult response = result.get();
                statuses.add(response.getResponse().getStatus());
                ids.add(idOf(response));
            }

            assertThat(statuses).containsOnlyOnce(201).filteredOn(code -> code != 201).containsOnly(200);
            assertThat(ids).containsOnly(ids.getFirst());
            assertThat(stock.orderCount(drug)).isEqualTo(1);
            assertThat(stock.reserved(drug)).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    private static org.springframework.test.web.servlet.RequestBuilder place(String nurseId, String key, String json) {
        return post("/orders").with(nurse(nurseId)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private static String idOf(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        int start = body.indexOf("\"id\":\"") + 6;
        return body.substring(start, body.indexOf('"', start));
    }

    private static String orderJson(String drugCode, int qty) {
        return """
                {"patientRef":"P-IDEM","drugCode":"%s","qty":%d,"ward":"CARDIO-2","room":"7"}
                """.formatted(drugCode, qty);
    }
}
