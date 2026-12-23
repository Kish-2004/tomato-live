package com.tomato.live.support;


import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderEvent;
import com.tomato.live.order.OrderEventRepository;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Component
@RequiredArgsConstructor
public class OrderDataTools {

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final DispatchOfferRepository offerRepository;
    private final RiderRepository riderRepository;

    public Map<String, Object> getOrderFacts(UUID orderId) {
        Optional<Order> opt = orderRepository.findById(orderId);
        if (opt.isEmpty()) {
            return Map.of("found", false, "order_id", orderId.toString());
        }
        Order order = opt.get();
        List<OrderEvent> events = orderEventRepository.findByOrderIdOrderByCreatedAtAsc(orderId);
        List<DispatchOffer> offers = offerRepository.findByOrderId(orderId);

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("found", true);
        facts.put("order_id", order.getId().toString());
        facts.put("status", order.getStatus().name());
        facts.put("payment_status", order.getPaymentStatus().name());
        facts.put("total", order.getTotal());
        facts.put("assigned_rider_id", order.getAssignedRiderId() != null ? order.getAssignedRiderId().toString() : null);
        facts.put("expired_offer_count", offers.stream().filter(o -> o.getStatus().name().equals("EXPIRED")).count());
        facts.put("delay_reason", classifyDelay(order, offers));
        facts.put("timeline", events.stream().map(e -> Map.of(
                "to", e.getToStatus(),
                "reason", e.getReason() != null ? e.getReason() : "",
                "at", e.getCreatedAt().toString()
        )).toList());

        if (order.getAssignedRiderId() != null) {
            riderRepository.findById(order.getAssignedRiderId()).ifPresent(rider -> {
                facts.put("rider_online", rider.isOnline());
                facts.put("rider_last_lat", rider.getLastLat());
                facts.put("rider_last_lng", rider.getLastLng());
            });
        }
        return facts;
    }

    private String classifyDelay(Order order, List<DispatchOffer> offers) {
        if (order.getDelayReason() != null) return order.getDelayReason();
        long expired = offers.stream().filter(o -> o.getStatus().name().equals("EXPIRED")).count();
        if (expired > 0 && order.getAssignedRiderId() == null) return "RIDER_TIMEOUT_REASSIGNING";
        if (order.getStatus().name().equals("READY") && order.getAssignedRiderId() == null) {
            long mins = Duration.between(
                    order.getReadyAt() != null ? order.getReadyAt() : order.getCreatedAt(),
                    Instant.now()).toMinutes();
            if (mins >= 2) return "HIGH_DEMAND_NO_RIDER";
        }
        if (order.getStatus().name().equals("PLACED") && order.getPaymentStatus().name().equals("PENDING")) {
            return "AWAITING_PAYMENT";
        }
        if (order.getStatus().name().equals("ACCEPTED")) {
            long mins = Duration.between(order.getCreatedAt(), Instant.now()).toMinutes();
            if (mins >= 15) return "RESTAURANT_PREP_DELAY";
        }
        return "ON_TRACK";
    }
}