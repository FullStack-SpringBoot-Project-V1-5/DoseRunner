package tn.rnu.eniso.doserunner.order.pres;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.order.facade.DispatchDecisionRelay;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "doserunner.order.dispatch-decision.relay-enabled", havingValue = "true",
        matchIfMissing = true)
public class DispatchDecisionSchedule {

    private static final Logger log = LoggerFactory.getLogger(DispatchDecisionSchedule.class);

    private final DispatchDecisionRelay relay;
    private final int batchSize;

    public DispatchDecisionSchedule(DispatchDecisionRelay relay,
                                    @Value("${doserunner.order.dispatch-decision.relay-batch-size:50}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("relay-batch-size must be at least 1");
        }
        this.relay = relay;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${doserunner.order.dispatch-decision.relay-delay-ms:500}")
    public void publishPending() {
        try {
            int published = 0;
            while (published < batchSize && relay.relayNext()) {
                published++;
            }
        } catch (RuntimeException error) {
            log.error("DispatchDecision publication failed; the pending decision is kept for retry", error);
        }
    }
}
