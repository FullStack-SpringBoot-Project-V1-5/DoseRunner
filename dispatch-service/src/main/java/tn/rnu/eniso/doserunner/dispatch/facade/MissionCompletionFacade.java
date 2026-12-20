package tn.rnu.eniso.doserunner.dispatch.facade;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.contracts.events.DeliveryConfirmed;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;
import tn.rnu.eniso.doserunner.dispatch.dao.DispatchMessageStore;

@Service
public class MissionCompletionFacade {
    private static final Logger log = LoggerFactory.getLogger(MissionCompletionFacade.class);
    private final DispatchMessageStore store;
    private final DispatchFacade dispatch;
    private final AvroMessageCodec codec;

    public MissionCompletionFacade(DispatchMessageStore store, DispatchFacade dispatch, AvroMessageCodec codec) {
        this.store = store; this.dispatch = dispatch; this.codec = codec;
    }

    @Transactional
    public void process(DeliveryConfirmed event) {
        var eventId = OrderValidatedFacade.uuid(event.getEventId());
        var order = OrderValidatedFacade.uuid(event.getOrderId());
        if (event.getRobotId() == null || event.getRobotId().isBlank())
            throw new IllegalArgumentException("Delivery without robot");
        String hash;
        try { hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(codec.encode(event))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        store.lock();
        var old = store.eventHashes(eventId);
        if (!old.isEmpty()) {
            if (!old.getFirst().equals(hash)) throw new IllegalArgumentException("Conflicting delivery eventId");
            log.info("Duplicate DeliveryConfirmed {} ignored", eventId);
            return;
        }
        if (dispatch.complete(order, event.getRobotId()))
            log.info("Mission for order {} completed; robot {} released", order, event.getRobotId());
        store.recordEvent(eventId, order, hash);
    }
}
