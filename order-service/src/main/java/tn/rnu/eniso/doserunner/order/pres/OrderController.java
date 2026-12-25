package tn.rnu.eniso.doserunner.order.pres;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tn.rnu.eniso.doserunner.order.facade.EtaView;
import tn.rnu.eniso.doserunner.order.facade.OrderFacade;
import tn.rnu.eniso.doserunner.order.facade.OrderTrackingFacade;
import tn.rnu.eniso.doserunner.order.facade.OrderView;
import tn.rnu.eniso.doserunner.order.facade.PageView;
import tn.rnu.eniso.doserunner.order.facade.PlacedOrder;
import tn.rnu.eniso.doserunner.order.facade.SagaFacade;
import tn.rnu.eniso.doserunner.order.shared.OrderStatus;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/orders")
public class OrderController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final OrderFacade orderFacade;
    private final OrderTrackingFacade trackingFacade;
    private final SagaFacade sagaFacade;
    private final CurrentActor currentActor;

    public OrderController(OrderFacade orderFacade, OrderTrackingFacade trackingFacade, SagaFacade sagaFacade,
                           CurrentActor currentActor) {
        this.orderFacade = orderFacade;
        this.trackingFacade = trackingFacade;
        this.sagaFacade = sagaFacade;
        this.currentActor = currentActor;
    }

    @PostMapping
    @PreAuthorize("hasRole('NURSE')")
    public ResponseEntity<OrderView> place(@Valid @RequestBody PlaceOrderRequest body,
                                           @RequestHeader(name = IDEMPOTENCY_KEY, required = false)
                                           String idempotencyKey, HttpServletRequest request) {
        String nurseId = currentActor.nurseId(request);
        if (idempotencyKey == null) {
            OrderView order = orderFacade.place(body.toCommand(), nurseId);
            return ResponseEntity.created(locationOf(order)).body(order);
        }
        PlacedOrder placed = orderFacade.placeOnce(body.toCommand(), nurseId, idempotencyKey);
        if (placed.replayed()) {
            return ResponseEntity.ok().location(locationOf(placed.order())).body(placed.order());
        }
        return ResponseEntity.created(locationOf(placed.order())).body(placed.order());
    }

    private static URI locationOf(OrderView order) {
        return ServletUriComponentsBuilder.fromCurrentRequestUri().path("/{id}").buildAndExpand(order.id()).toUri();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('NURSE', 'PHARMACIST', 'AUDITOR')")
    public OrderView get(@PathVariable UUID id) {
        return orderFacade.get(id);
    }

    @PostMapping("/{id}/delivery")
    @PreAuthorize("hasRole('NURSE')")
    public OrderView confirmDelivery(@PathVariable UUID id, @Valid @RequestBody HandoverRequest body,
                                     HttpServletRequest request) {
        return sagaFacade.confirmDelivery(id, body.robotId(), currentActor.nurseId(request));
    }

    @GetMapping("/{id}/eta")
    @PreAuthorize("hasAnyRole('NURSE', 'PHARMACIST')")
    public EtaView eta(@PathVariable UUID id) {
        return trackingFacade.eta(id);
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('NURSE', 'PHARMACIST')")
    public PageView<OrderView> search(@RequestParam(required = false) OrderStatus status,
                                      @RequestParam(required = false) String ward,
                                      @RequestParam(defaultValue = "0") @Min(0) int page,
                                      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return orderFacade.search(status, ward, page, size);
    }
}
