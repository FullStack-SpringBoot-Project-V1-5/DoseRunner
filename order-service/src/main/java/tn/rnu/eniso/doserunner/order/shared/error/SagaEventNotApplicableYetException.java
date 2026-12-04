package tn.rnu.eniso.doserunner.order.shared.error;

import tn.rnu.eniso.doserunner.order.shared.OrderStatus;

import java.util.UUID;

public class SagaEventNotApplicableYetException extends OrderServiceException {

    public SagaEventNotApplicableYetException(String eventType, UUID orderId, OrderStatus status) {
        super(ErrorKind.CONFLICT, eventType + " for order " + orderId + " arrived while the order is " + status
                + ": retried after redelivery");
    }
}
