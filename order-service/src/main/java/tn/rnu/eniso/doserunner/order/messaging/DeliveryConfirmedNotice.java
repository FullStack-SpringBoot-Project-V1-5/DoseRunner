package tn.rnu.eniso.doserunner.order.messaging;

import java.time.Instant;
import java.util.UUID;

public record DeliveryConfirmedNotice(UUID eventId, UUID orderId, String robotId, String nurseId,
                                      Instant occurredAt) {
}
