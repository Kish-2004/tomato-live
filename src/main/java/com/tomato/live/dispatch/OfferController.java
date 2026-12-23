package com.tomato.live.dispatch;


import com.tomato.live.common.ApiException;
import com.tomato.live.metrics.DispatchMetrics;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@RequiredArgsConstructor
public class OfferController {

    private final DispatchOfferRepository offerRepository;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final DispatchMetrics dispatchMetrics;

    @PostMapping("/{riderId}/offers/{offerId}/accept")
    @Transactional
    public Map<String, Object> acceptOffer(
            @PathVariable UUID riderId,
            @PathVariable UUID offerId) {

        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "Offer not found"));

        if (!offer.getRiderId().equals(riderId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Offer does not belong to this rider");
        }

        if (offer.getStatus() != OfferStatus.PENDING) {
            throw new ApiException(HttpStatus.CONFLICT, "OFFER_NOT_PENDING", "Offer is already " + offer.getStatus());
        }

        if (Instant.now().isAfter(offer.getExpiresAt())) {
            offer.setStatus(OfferStatus.EXPIRED);
            offerRepository.save(offer);
            throw new ApiException(HttpStatus.GONE, "OFFER_EXPIRED", "Offer acceptance window (30s) has expired");
        }

        Order order = orderRepository.findByIdForUpdate(offer.getOrderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));

        if (order.getAssignedRiderId() != null) {
            offer.setStatus(OfferStatus.REJECTED);
            offerRepository.save(offer);
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_ALREADY_ASSIGNED", "Order already assigned to another rider");
        }

        Rider rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND", "Rider not found"));

        if (rider.getActiveOrderCount() >= rider.getCapacity()) {
            throw new ApiException(HttpStatus.CONFLICT, "RIDER_AT_CAPACITY", "Rider has reached maximum capacity");
        }

        // Atomic assignment
        Instant now = Instant.now();
        offer.setStatus(OfferStatus.ACCEPTED);
        offerRepository.save(offer);

        order.setAssignedRiderId(riderId);
        order.setAssignedAt(now);
        orderRepository.save(order);

        rider.setActiveOrderCount(rider.getActiveOrderCount() + 1);
        riderRepository.save(rider);

        if (order.getReadyAt() != null) {
            dispatchMetrics.recordDispatchLatencyMs(Duration.between(order.getReadyAt(), now).toMillis());
        }

        return Map.of(
                "status", "accepted",
                "offer_id", offerId.toString(),
                "order_id", order.getId().toString(),
                "rider_id", riderId.toString()
        );
    }
}