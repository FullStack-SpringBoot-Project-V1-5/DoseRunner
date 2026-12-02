package tn.rnu.eniso.doserunner.contracts.messaging;

public final class Addresses {

    public static final String EVENTS = "doserunner.events";

    public static final String ROBOT_COMMANDS = "robot.commands";

    public static final String ROBOT_TELEMETRY = "robot.telemetry";

    public static final String DLQ = "DLQ";

    public static final String EXPIRY_QUEUE = "ExpiryQueue";

    public static final String QUEUE_ORDER_SERVICE = "order-service";
    public static final String QUEUE_DISPATCH_SERVICE = "dispatch-service";
    public static final String QUEUE_CUSTODY_SERVICE = "custody-service";

    public static final String QUEUE_DISPATCH_TELEMETRY = "dispatch-service.telemetry";

    public static String fqqn(String address, String queue) {
        return address + "::" + queue;
    }

    private Addresses() {
    }
}
