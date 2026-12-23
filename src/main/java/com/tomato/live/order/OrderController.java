
package com.tomato.live.order;

import com.tomato.live.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    public record CreateOrderRequest(
            @NotNull UUID restaurant_id,
            @NotNull @DecimalMin("0.01") BigDecimal total,
            Double pickup_lat,
            Double pickup_lng,
            Double delivery_lat,
            Double delivery_lng
    ) {}

    public record UpdateStatusRequest(
            @NotNull String status,
            String reason
    ) {}

    @PostMapping
    public ResponseEntity<Map<String, Object>> createOrder(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest req,
            Authentication auth) {

        UUID customerId = UUID.fromString(auth.getName());

        Order order = orderService.createOrder(
                idempotencyKey,
                customerId,
                req.restaurant_id(),
                req.total(),
                req.pickup_lat() != null ? req.pickup_lat() : 12.9716,
                req.pickup_lng() != null ? req.pickup_lng() : 77.5946,
                req.delivery_lat() != null ? req.delivery_lat() : 12.9816,
                req.delivery_lng() != null ? req.delivery_lng() : 77.6046
        );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(orderService.toResponse(order));
    }

    @GetMapping("/{id}")
    public Map<String, Object> getOrder(@PathVariable UUID id) {
        return orderService.toResponse(orderService.getOrder(id));
    }

    @PostMapping("/{id}/status")
    public Map<String, Object> updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateStatusRequest req,
            Authentication auth) {

        OrderStatus nextStatus;

        try {
            nextStatus = OrderStatus.valueOf(req.status().trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_STATUS",
                    "Unknown status: " + req.status()
            );
        }

        UUID actorId = UUID.fromString(auth.getName());

        Order updated = orderService.transitionStatus(
                id, nextStatus, actorId, req.reason()
        );

        return orderService.toResponse(updated);
    }
}
