package tn.rnu.eniso.doserunner.order.facade;

import tn.rnu.eniso.doserunner.order.shared.OrderStatus;

import java.util.UUID;

public record EtaView(UUID orderId, OrderStatus status, Source source, Integer etaSeconds, String robotId,
                      String message) {

    public enum Source {
        ASSIGNED_ROBOT,
        DISPATCH_ESTIMATE,
        UNAVAILABLE,
        NOT_APPLICABLE
    }

    public static final String DISPATCH_UNREACHABLE_MESSAGE = "ETA unknown, order queued";
    public static final String NO_ROBOT_FREE_MESSAGE = "No robot free yet, order queued";
}
