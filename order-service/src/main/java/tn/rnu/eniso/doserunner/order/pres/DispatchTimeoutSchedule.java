package tn.rnu.eniso.doserunner.order.pres;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.order.facade.DispatchTimeoutRelay;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "doserunner.order.dispatch-timeout.relay-enabled", havingValue = "true", matchIfMissing = true)
public class DispatchTimeoutSchedule {
    private final DispatchTimeoutRelay relay;

    public DispatchTimeoutSchedule(DispatchTimeoutRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${doserunner.order.dispatch-timeout.relay-delay-ms:1000}")
    public void publishPending() {
        try {
            relay.relayNext();
        } catch (RuntimeException error) {
            LoggerFactory.getLogger(DispatchTimeoutSchedule.class)
                    .error("Timeout publication failed; pending intent retained for retry", error);
        }
    }
}
