package tn.rnu.eniso.doserunner.dispatch.facade;

import java.util.UUID;
import java.util.HexFormat;
import java.security.MessageDigest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.OrderValidated;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.dispatch.dao.DispatchMessageStore;

@Service
public class MissionAbortFacade {
    private final DispatchMessageStore store;
    private final DispatchFacade dispatch;
    private final OrderValidatedFacade validation;
    private final AvroMessageCodec codec;

    public MissionAbortFacade(DispatchMessageStore store, DispatchFacade dispatch, OrderValidatedFacade validation,
                              AvroMessageCodec codec) {
        this.store = store; this.dispatch = dispatch; this.validation = validation; this.codec = codec;
    }

    @Transactional
    public void process(MissionAborted event, String trace) {
        var eventId = OrderValidatedFacade.uuid(event.getEventId());
        var order = OrderValidatedFacade.uuid(event.getOrderId());
        var mission = OrderValidatedFacade.uuid(event.getMissionId());
        if (event.getOccurredAt() == null || event.getReason() == null || event.getRobotId() == null
                || event.getRobotId().isBlank() || trace == null || trace.isBlank())
            throw new IllegalArgumentException("Incomplete abort");
        String hash;
        try { hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(codec.encode(event))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        store.lock();
        var old = store.eventHashes(eventId);
        if (!old.isEmpty()) {
            if (!old.getFirst().equals(hash)) throw new IllegalArgumentException("Conflicting abort eventId");
            return;
        }
        var binding = store.abortBinding(mission, order, event.getRobotId());
        if (binding.isEmpty()) throw new IllegalArgumentException("Unknown abort binding");
        if (binding.getFirst().equals("ASSIGNED")) {
            dispatch.abort(order, mission, event.getRobotId());
            store.suppressMission(mission);
            boolean replaceable = java.util.Set.of("LOW_BATTERY", "ROBOT_FAULT", "PATH_BLOCKED").contains(event.getReason().name());
            store.recordRecovery(order, mission, replaceable, trace);
        }
        store.recordEvent(eventId, order, hash);
    }

    @Transactional
    public boolean recoverNext() {
        store.lock();
        for (var order : store.pendingRecovery()) {
            var payload = store.validationPayload(order);
            if (payload == null) throw new IllegalStateException("Legacy validation requires reconciliation");
            var mission = dispatch.assignReplacement(order);
            if (mission.isEmpty()) continue;
            validation.stage(codec.decode(payload, OrderValidated.class), store.recoveryTrace(order), mission.get());
            store.stopRecovery(order);
            return true;
        }
        return false;
    }
}
