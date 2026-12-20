package tn.rnu.eniso.doserunner.contracts.messaging;

public final class MessageHeaders {

    public static final String EVENT_TYPE = "eventType";

    public static final String TRACE_ID = "traceId";

    public static final String ORDER_ID = "orderId";

    public static final String ROBOT_ID = "robotId";

    public static final String GROUP_ID = "JMSXGroupID";

    public static final String SCHEDULED_DELIVERY_TIME = "_AMQ_SCHED_DELIVERY";

    private MessageHeaders() {
    }
}
