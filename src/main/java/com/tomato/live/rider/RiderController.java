package com.tomato.live.rider;

import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.tracking.TrackingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@RequiredArgsConstructor
public class RiderController {

    private final LocationService locationService;
    private final DispatchOfferRepository offerRepository;
    private final OrderRepository orderRepository;
    private final TrackingService trackingService;

    public record LocationPingRequest(@NotNull Double lat, @NotNull Double lng) {}

    @PostMapping("/{id}/location")
    public Map<String, Object> updateLocation(
            @PathVariable UUID id,
            @Valid @RequestBody LocationPingRequest req) {
        locationService.recordPing(id, req.lat(), req.lng());

        // Push live location + updated ETA to SSE subscribers for active orders
        List<Order> active = orderRepository.findByAssignedRiderIdAndStatusIn(
                id, List.of(OrderStatus.READY, OrderStatus.PICKED_UP));
        trackingService.publishRiderLocation(id, req.lat(), req.lng(), active);

        return Map.of("status", "ok", "rider_id", id.toString(), "lat", req.lat(), "lng", req.lng());
    }

    @GetMapping("/{id}/offers")
    public Map<String, Object> getOffers(@PathVariable UUID id) {
        List<DispatchOffer> pending = offerRepository.findByRiderIdAndStatusAndExpiresAtAfter(
                id, OfferStatus.PENDING, Instant.now());

        List<Map<String, String>> offersOut = pending.stream()
                .map(o -> Map.of(
                        "offer_id", o.getId().toString(),
                        "order_id", o.getOrderId().toString()
                ))
                .toList();

        return Map.of("offers", offersOut);
    }
}