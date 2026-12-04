package tn.rnu.eniso.doserunner.order.shared.error;

import java.util.UUID;

public class SagaEventRejectedException extends OrderServiceException {

    public SagaEventRejectedException(String eventType, UUID orderId, String reason) {
        super(ErrorKind.INVALID, eventType + " rejected for order " + orderId + ": " + reason);
    }
}
