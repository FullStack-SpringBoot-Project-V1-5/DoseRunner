package tn.rnu.eniso.doserunner.order.facade;

import org.springframework.stereotype.Service;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderRepository;
import tn.rnu.eniso.doserunner.order.dao.WardEntity;
import tn.rnu.eniso.doserunner.order.dao.WardRepository;
import tn.rnu.eniso.doserunner.order.fleet.EtaEstimate;
import tn.rnu.eniso.doserunner.order.fleet.FleetEtaClient;
import tn.rnu.eniso.doserunner.order.shared.error.NotFoundException;

import java.util.UUID;

@Service
public class OrderTrackingFacade {

    private final MedicationOrderRepository orders;
    private final WardRepository wards;
    private final FleetEtaClient fleet;

    public OrderTrackingFacade(MedicationOrderRepository orders, WardRepository wards, FleetEtaClient fleet) {
        this.orders = orders;
        this.wards = wards;
        this.fleet = fleet;
    }

    public EtaView eta(UUID orderId) {
        MedicationOrderEntity order = orders.findById(orderId)
                .orElseThrow(() -> new NotFoundException("Order", orderId));
        return switch (order.getStatus()) {
            case PLACED, VALIDATED -> askDispatch(order);
            case ASSIGNED -> fromMission(order, "Robot " + order.getRobotId() + " assigned");
            case PICKED_UP -> fromMission(order, "Robot " + order.getRobotId() + " is on the way");
            case DELIVERED, CANCELLED, MANUAL_DELIVERY -> new EtaView(order.getId(), order.getStatus(),
                    EtaView.Source.NOT_APPLICABLE, null, order.getRobotId(), "No robot delivery pending");
        };
    }

    private EtaView askDispatch(MedicationOrderEntity order) {
        WardEntity ward = wards.findById(order.getWardCode())
                .orElseThrow(() -> new IllegalStateException("Ward " + order.getWardCode() + " disappeared"));
        EtaEstimate estimate = fleet.estimate(order.getId(), ward.getCode(), order.getRoom(), ward.getGridX(),
                ward.getGridY(), order.isControlled());
        return switch (estimate.availability()) {
            case AVAILABLE -> new EtaView(order.getId(), order.getStatus(), EtaView.Source.DISPATCH_ESTIMATE,
                    estimate.etaSeconds(), estimate.robotId(), "Estimated by dispatch");
            case NO_ROBOT_FREE -> new EtaView(order.getId(), order.getStatus(), EtaView.Source.UNAVAILABLE,
                    null, null, EtaView.NO_ROBOT_FREE_MESSAGE);
            case DISPATCH_UNREACHABLE -> new EtaView(order.getId(), order.getStatus(), EtaView.Source.UNAVAILABLE,
                    null, null, EtaView.DISPATCH_UNREACHABLE_MESSAGE);
        };
    }

    private static EtaView fromMission(MedicationOrderEntity order, String message) {
        return new EtaView(order.getId(), order.getStatus(), EtaView.Source.ASSIGNED_ROBOT, order.getEtaSeconds(),
                order.getRobotId(), message);
    }
}
