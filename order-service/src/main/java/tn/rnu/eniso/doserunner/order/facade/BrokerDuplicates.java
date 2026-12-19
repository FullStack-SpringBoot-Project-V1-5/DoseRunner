package tn.rnu.eniso.doserunner.order.facade;

import org.apache.activemq.artemis.api.core.ActiveMQDuplicateIdException;

final class BrokerDuplicates {

    static boolean confirmed(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ActiveMQDuplicateIdException) {
                return true;
            }
        }
        return false;
    }

    private BrokerDuplicates() {
    }
}
