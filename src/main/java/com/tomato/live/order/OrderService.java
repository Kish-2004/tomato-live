package com.tomato.live.order;

import com.tomato.live.common.ApiException;
import com.tomato.live.dispatch.DispatchProducer;
import com.tomato.live.tracking.TrackingService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final DispatchProducer dispatchProducer;
    private final TrackingService trackingService;

    @Transactional
    public Order createOrder(
            String idempotencyKey,
            UUID customerId,
            UUID restaurantId,
            BigDecimal total,
            double pickupLat,
            double pickupLng,
            double deliveryLat,
            double deliveryLng) {

        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<IdempotencyRecord> existing = idempotencyRepository.findById(idempotencyKey);
            if (existing.isPresent()) {
                return orderRepository.findById(existing.get().getOrderId())
                        .orElseThrow(
                                () -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
            }
        }

        Order order = orderRepository.save(Order.builder()
                .customerId(customerId)
                .restaurantId(restaurantId)
                .status(OrderStatus.PLACED)
                .paymentStatus(PaymentStatus.PENDING)
                .total(total)
                .pickupLat(pickupLat)
                .pickupLng(pickupLng)
                .deliveryLat(deliveryLat)
                .deliveryLng(deliveryLng)
                .build());

        orderEventRepository.save(OrderEvent.builder()
                .orderId(order.getId())
                .fromStatus(null)
                .toStatus(OrderStatus.PLACED.name())
                .actorId(customerId)
                .reason("Order placed")
                .build());

        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            idempotencyRepository.save(IdempotencyRecord.builder()
                    .idempotencyKey(idempotencyKey)
                    .orderId(order.getId())
                    .build());
        }

        return order;
    }

    @Transactional(readOnly = true)
    public Order getOrder(UUID orderId) {
        return orderRepository.findById(orderId)
                .orElseThrow(
                        () -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found: " + orderId));
    }

    @Transactional
    public Order transitionStatus(UUID orderId, OrderStatus nextStatus, UUID actorId, String reason) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(
                        () -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found: " + orderId));

        OrderStatus current = order.getStatus();
        if (!current.canTransitionTo(nextStatus)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "INVALID_STATE_TRANSITION",
                    "Cannot transition order from " + current + " to " + nextStatus);
        }

        // M6 rule: only accept the order after payment succeeds
        if (nextStatus == OrderStatus.ACCEPTED && order.getPaymentStatus() != PaymentStatus.PAID) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "PAYMENT_REQUIRED",
                    "Order cannot be accepted before payment succeeds");
        }

        Instant now = Instant.now();
        order.setStatus(nextStatus);
        if (nextStatus == OrderStatus.READY) {
            order.setReadyAt(now);
        } else if (nextStatus == OrderStatus.PICKED_UP) {
            order.setPickedUpAt(now);
        } else if (nextStatus == OrderStatus.DELIVERED) {
            order.setDeliveredAt(now);
        }

        Order saved = orderRepository.save(order);

        orderEventRepository.save(OrderEvent.builder()
                .orderId(orderId)
                .fromStatus(current.name())
                .toStatus(nextStatus.name())
                .actorId(actorId)
                .reason(reason != null ? reason : "Status changed to " + nextStatus)
                .build());

        // Async Redis dispatch queue trigger
        if (nextStatus == OrderStatus.READY) {
            dispatchProducer.enqueueOrder(orderId, 1);
        }

        // Push live status update to SSE tracking subscribers
        trackingService.publishOrderUpdate(saved);

        return saved;
    }

    public Map<String, Object> toResponse(Order order) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", order.getId().toString());
        map.put("customer_id", order.getCustomerId().toString());
        map.put("restaurant_id", order.getRestaurantId().toString());
        map.put("assigned_rider_id", order.getAssignedRiderId() != null ? order.getAssignedRiderId().toString() : null);
        map.put("status", order.getStatus().name());
        map.put("payment_status", order.getPaymentStatus().name());
        map.put("total", order.getTotal());
        map.put("pickup_lat", order.getPickupLat());
        map.put("pickup_lng", order.getPickupLng());
        map.put("delivery_lat", order.getDeliveryLat());
        map.put("delivery_lng", order.getDeliveryLng());
        map.put("created_at", order.getCreatedAt().toString());
        map.put("updated_at", order.getUpdatedAt().toString());
        return map;
    }
}