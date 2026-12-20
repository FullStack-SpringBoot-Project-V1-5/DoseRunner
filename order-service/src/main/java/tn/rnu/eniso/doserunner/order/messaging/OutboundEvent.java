package tn.rnu.eniso.doserunner.order.messaging;

import java.util.UUID;

public record OutboundEvent(UUID eventId, String eventType, UUID orderId, byte[] payload) {
}
