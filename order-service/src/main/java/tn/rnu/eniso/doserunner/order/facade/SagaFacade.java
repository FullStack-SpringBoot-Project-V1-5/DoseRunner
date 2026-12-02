package tn.rnu.eniso.doserunner.order.facade;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.rnu.eniso.doserunner.contracts.events.DeliveryConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.DispatchTimedOut;
import tn.rnu.eniso.doserunner.contracts.events.MissionAborted;
import tn.rnu.eniso.doserunner.contracts.events.PickupConfirmed;
import tn.rnu.eniso.doserunner.contracts.events.RobotAssigned;
import tn.rnu.eniso.doserunner.order.bo.SagaBO;
import tn.rnu.eniso.doserunner.order.bo.SagaStep;
import tn.rnu.eniso.doserunner.order.bo.StockBO;
import tn.rnu.eniso.doserunner.order.bo.StockEffect;
import tn.rnu.eniso.doserunner.order.dao.DispatchTimeoutStore;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderEntity;
import tn.rnu.eniso.doserunner.order.dao.MedicationOrderRepository;
import tn.rnu.eniso.doserunner.order.dao.ProcessedEventStore;
import tn.rnu.eniso.doserunner.order.dao.StockItemEntity;
import tn.rnu.eniso.doserunner.order.dao.StockItemRepository;
import tn.rnu.eniso.doserunner.order.messaging.DeliveryConfirmedNotice;
import tn.rnu.eniso.doserunner.order.messaging.OrderEventPublisher;
import tn.rnu.eniso.doserunner.order.messaging.PickupConfirmedNotice;
import tn.rnu.eniso.doserunner.order.shared.error.InvalidOrderException;
import tn.rnu.eniso.doserunner.order.shared.error.NotFoundException;
import tn.rnu.eniso.doserunner.order.shared.error.SagaEventRejectedException;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class SagaFacade {

    private static final Logger log = LoggerFactory.getLogger(SagaFacade.class);

    private static final String PICKUP_CONFIRMED = "PickupConfirmed";
    private static final String DELIVERY_CONFIRMED = "DeliveryConfirmed";

    private final MedicationOrderRepository orders;
    private final StockItemRepository stockItems;
    private final ProcessedEventStore processedEvents;
    private final DispatchTimeoutStore dispatchTimeouts;
    private final SagaBO sagaBO;
    private final StockBO stockBO;
    private final OrderEventPublisher events;
    private final Clock clock;

    public SagaFacade(MedicationOrderRepository orders, StockItemRepository stockItems,
                      ProcessedEventStore processedEvents, DispatchTimeoutStore dispatchTimeouts, SagaBO sagaBO,
                      StockBO stockBO, OrderEventPublisher events, Clock clock) {
        this.orders = orders;
        this.stockItems = stockItems;
        this.processedEvents = processedEvents;
        this.dispatchTimeouts = dispatchTimeouts;
        this.sagaBO = sagaBO;
        this.stockBO = stockBO;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    public SagaOutcome onRobotAssigned(RobotAssigned event) {
        return handle("RobotAssigned", event.getEventId(), event.getOrderId(),
                (order, now) -> sagaBO.assign(order, event.getRobotId(), event.getMissionId(),
                        event.getEtaSeconds(), now));
    }

    @Transactional
    public SagaOutcome onPickupConfirmed(PickupConfirmed event) {
        return handle(PICKUP_CONFIRMED, event.getEventId(), event.getOrderId(),
                (order, now) -> sagaBO.pickUp(order, event.getRobotId(), now));
    }

    @Transactional
    public SagaOutcome onDeliveryConfirmed(DeliveryConfirmed event) {
        return handle(DELIVERY_CONFIRMED, event.getEventId(), event.getOrderId(),
                (order, now) -> sagaBO.deliver(order, event.getRobotId(), event.getNurseId(), now));
    }

    @Transactional
    public SagaOutcome onMissionAborted(MissionAborted event) {
        return handle("MissionAborted", event.getEventId(), event.getOrderId(),
                (order, now) -> sagaBO.abortMission(order, event.getMissionId(), event.getReason().name(),
                        dispatchDeadlinePassed(order.getId(), now), now));
    }

    @Transactional
    public SagaOutcome onDispatchTimedOut(DispatchTimedOut event) {
        return handle("DispatchTimedOut", event.getEventId(), event.getOrderId(),
                (order, now) -> sagaBO.timeOut(order, now));
    }

    @Transactional
    public OrderView confirmPickup(UUID orderId, String robotId, String pharmacistId) {
        requireActor(pharmacistId, "pharmacistId");
        MedicationOrderEntity order = load(orderId);
        Instant now = clock.instant();
        applyStockEffect(order, sagaBO.confirmPickup(order, robotId, now));
        UUID eventId = recordOwnEvent(PICKUP_CONFIRMED, orderId, now);
        events.publish(new PickupConfirmedNotice(eventId, orderId, robotId, pharmacistId, now));
        log.info("Order {} handed to robot {} by pharmacist {}", orderId, robotId, pharmacistId);
        return OrderView.from(order);
    }

    @Transactional
    public OrderView confirmDelivery(UUID orderId, String robotId, String nurseId) {
        requireActor(nurseId, "nurseId");
        MedicationOrderEntity order = load(orderId);
        Instant now = clock.instant();
        applyStockEffect(order, sagaBO.confirmDelivery(order, robotId, nurseId, now));
        UUID eventId = recordOwnEvent(DELIVERY_CONFIRMED, orderId, now);
        events.publish(new DeliveryConfirmedNotice(eventId, orderId, robotId, nurseId, now));
        log.info("Order {} received from robot {} by nurse {}", orderId, robotId, nurseId);
        return OrderView.from(order);
    }

    private SagaOutcome handle(String eventType, String rawEventId, String rawOrderId, SagaRule rule) {
        UUID eventId = canonicalUuid(eventType, "eventId", rawEventId);
        UUID orderId = canonicalUuid(eventType, "orderId", rawOrderId);
        Instant now = clock.instant();
        if (!processedEvents.markProcessed(eventId, eventType, orderId, now)) {
            log.info("{} {} for order {} already processed, duplicate ignored", eventType, eventId, orderId);
            return SagaOutcome.DUPLICATE;
        }
        MedicationOrderEntity order = load(orderId);
        SagaStep step = rule.apply(order, now);
        if (!step.applied()) {
            log.info("{} {} ignored for order {}: {}", eventType, eventId, orderId, step.ignoredBecause());
            return SagaOutcome.IGNORED;
        }
        applyStockEffect(order, step);
        log.info("{} {} applied: order {} is now {}", eventType, eventId, orderId, order.getStatus());
        return SagaOutcome.APPLIED;
    }

    private UUID recordOwnEvent(String eventType, UUID orderId, Instant now) {
        UUID eventId = UUID.randomUUID();
        processedEvents.markProcessed(eventId, eventType, orderId, now);
        return eventId;
    }

    private void applyStockEffect(MedicationOrderEntity order, SagaStep step) {
        if (step.stockEffect() == StockEffect.NONE) {
            return;
        }
        StockItemEntity stock = stockItems.findForUpdate(order.getDrugCode())
                .orElseThrow(() -> new IllegalStateException("No stock row for " + order.getDrugCode()));
        if (step.stockEffect() == StockEffect.CONSUME) {
            stockBO.consume(stock, order.getQty());
        } else {
            stockBO.release(stock, order.getQty());
        }
        log.info("Stock {} for order {}: {} x {}", step.stockEffect(), order.getId(), order.getQty(),
                order.getDrugCode());
    }

    private MedicationOrderEntity load(UUID orderId) {
        return orders.findById(orderId).orElseThrow(() -> new NotFoundException("Order", orderId));
    }

    private boolean dispatchDeadlinePassed(UUID orderId, Instant now) {
        return dispatchTimeouts.deadlineOf(orderId).map(deadline -> !now.isBefore(deadline)).orElse(false);
    }

    private static void requireActor(String actorId, String field) {
        if (actorId == null || actorId.isBlank()) {
            throw new InvalidOrderException(field + " is required");
        }
    }

    private static UUID canonicalUuid(String eventType, String field, String value) {
        UUID parsed = parseUuidOrNull(value);
        if (parsed == null || !parsed.toString().equals(value)) {
            throw new SagaEventRejectedException(eventType, null, field + " '" + value + "' is not a canonical UUID");
        }
        return parsed;
    }

    private static UUID parseUuidOrNull(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }

    @FunctionalInterface
    private interface SagaRule {
        SagaStep apply(MedicationOrderEntity order, Instant now);
    }
}
