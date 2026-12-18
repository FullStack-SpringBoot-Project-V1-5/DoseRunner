package tn.rnu.eniso.doserunner.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import tn.rnu.eniso.doserunner.order.support.ContainersSupport;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static tn.rnu.eniso.doserunner.order.support.AuthTokens.nurse;

@SpringBootTest(properties = {
        "doserunner.ratelimit.capacity=2",
        "doserunner.ratelimit.refill-per-minute=1"})
@AutoConfigureMockMvc
class OrderRateLimitIT extends ContainersSupport {

    @Autowired
    private MockMvc mvc;

    @Test
    void aCallerOverItsBucketGets429ApiErrorWithRetryAfterAndTraceId() throws Exception {
        mvc.perform(get("/formulary").with(nurse("u-nurse-burst"))).andExpect(status().isOk());
        mvc.perform(get("/formulary").with(nurse("u-nurse-burst"))).andExpect(status().isOk());

        mvc.perform(get("/formulary").with(nurse("u-nurse-burst")).header("x-request-id", "rate-limit-429"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.traceId").value("rate-limit-429"));
    }

    @Test
    void bucketsArePerTokenSubject() throws Exception {
        mvc.perform(get("/formulary").with(nurse("u-nurse-a"))).andExpect(status().isOk());
        mvc.perform(get("/formulary").with(nurse("u-nurse-a"))).andExpect(status().isOk());
        mvc.perform(get("/formulary").with(nurse("u-nurse-a"))).andExpect(status().isTooManyRequests());

        mvc.perform(get("/formulary").with(nurse("u-nurse-b"))).andExpect(status().isOk());
    }

    @Test
    void healthProbesAreNeverRateLimited() throws Exception {
        for (int call = 0; call < 5; call++) {
            mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        }
    }
}
