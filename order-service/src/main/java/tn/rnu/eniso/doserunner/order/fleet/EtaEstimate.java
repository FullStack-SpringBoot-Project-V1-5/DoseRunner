package tn.rnu.eniso.doserunner.order.fleet;

public record EtaEstimate(Availability availability, Integer etaSeconds, String robotId) {

    public enum Availability {
        AVAILABLE,
        NO_ROBOT_FREE,
        DISPATCH_UNREACHABLE
    }

    static EtaEstimate available(int etaSeconds, String robotId) {
        return new EtaEstimate(Availability.AVAILABLE, etaSeconds, robotId);
    }

    static EtaEstimate noRobotFree() {
        return new EtaEstimate(Availability.NO_ROBOT_FREE, null, null);
    }

    static EtaEstimate dispatchUnreachable() {
        return new EtaEstimate(Availability.DISPATCH_UNREACHABLE, null, null);
    }
}
