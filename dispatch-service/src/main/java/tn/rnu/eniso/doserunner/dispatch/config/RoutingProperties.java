package tn.rnu.eniso.doserunner.dispatch.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Deployment coordinates kept in sync with the order-service ward catalog. */
@ConfigurationProperties("dispatch.routing")
public record RoutingProperties(Map<String,DeliveryPoint> deliveryPoints) {
    public record DeliveryPoint(int x, int y) {}
}
