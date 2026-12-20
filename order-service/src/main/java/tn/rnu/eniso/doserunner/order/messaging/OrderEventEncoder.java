package tn.rnu.eniso.doserunner.order.messaging;

import org.apache.avro.specific.SpecificRecord;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.contracts.messaging.AvroMessageCodec;

import java.util.UUID;

@Component
public class OrderEventEncoder {

    private final AvroMessageCodec codec;

    public OrderEventEncoder(AvroMessageCodec codec) {
        this.codec = codec;
    }

    public OutboundEvent encode(OrderPlacedNotice notice) {
        return encode(OrderEventMapper.toAvro(notice), notice.orderId());
    }

    public OutboundEvent encode(OrderValidatedNotice notice) {
        return encode(OrderEventMapper.toAvro(notice), notice.orderId());
    }

    public OutboundEvent encode(PickupConfirmedNotice notice) {
        return encode(OrderEventMapper.toAvro(notice), notice.orderId());
    }

    public OutboundEvent encode(DeliveryConfirmedNotice notice) {
        return encode(OrderEventMapper.toAvro(notice), notice.orderId());
    }

    private OutboundEvent encode(SpecificRecord event, UUID orderId) {
        UUID eventId = UUID.fromString(event.get(event.getSchema().getField("eventId").pos()).toString());
        return new OutboundEvent(eventId, AvroMessageCodec.eventType(event), orderId, codec.encode(event));
    }
}
