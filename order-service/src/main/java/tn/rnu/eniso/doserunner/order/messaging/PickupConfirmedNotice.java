package tn.rnu.eniso.doserunner.order.messaging;

import java.time.Instant;
import java.util.UUID;

public record PickupConfirmedNotice(UUID eventId, UUID orderId, String robotId, String pharmacistId,
                                    Instant occurredAt) {
}
