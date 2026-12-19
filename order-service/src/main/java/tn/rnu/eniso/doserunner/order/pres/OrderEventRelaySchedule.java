package tn.rnu.eniso.doserunner.order.pres;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.order.facade.OrderEventRelay;

@Component("orderOutbox")
@EnableScheduling
@ConditionalOnProperty(name = "doserunner.order.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
public class OrderEventRelaySchedule implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(OrderEventRelaySchedule.class);
    private static final int MAX_PER_TICK = 100;

    private final OrderEventRelay relay;

    public OrderEventRelaySchedule(OrderEventRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${doserunner.order.outbox.relay-delay-ms:250}")
    public void publishPending() {
        try {
            for (int i = 0; i < MAX_PER_TICK; i++) {
                if (relay.relayNext() != OrderEventRelay.Result.SENT) {
                    return;
                }
            }
        } catch (RuntimeException error) {
            log.error("Outbox relay failed; pending events are kept for the next run", error);
        }
    }

    @Override
    public Health health() {
        var backlog = relay.backlog();
        return Health.up().withDetail("pending", backlog.pending())
                .withDetail("oldestPendingSeconds", backlog.oldestPendingSeconds()).build();
    }
}
