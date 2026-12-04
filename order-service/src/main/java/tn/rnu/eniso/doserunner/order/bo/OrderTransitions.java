package tn.rnu.eniso.doserunner.order.bo;

import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;
import tn.rnu.eniso.doserunner.order.shared.error.IllegalOrderTransitionException;

import java.time.Instant;

final class OrderTransitions {

    static void moveTo(MedicationOrderEntity order, OrderStatus next, Instant now) {
        if (!order.getStatus().canMoveTo(next)) {
            throw new IllegalOrderTransitionException(order.getId(), order.getStatus(), next);
        }
        order.setStatus(next);
        order.setUpdatedAt(now);
    }

    private OrderTransitions() {
    }
}
