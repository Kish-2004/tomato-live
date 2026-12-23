package com.tomato.live.payment;


import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.ApiException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.PaymentStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final HmacVerifier hmacVerifier;
    private final WebhookEventRepository webhookEventRepository;
    private final OrderRepository orderRepository;
    private final ObjectMapper objectMapper;

    @PostMapping("/webhook")
    @Transactional
    public Map<String, Object> handleWebhook(
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody String rawBody) {

        hmacVerifier.verify(signature, rawBody);

        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_JSON", "Malformed webhook payload");
        }

        String eventId = root.path("id").asText(null);
        String eventType = root.path("type").asText(null);
        String orderIdStr = root.path("data").path("order_id").asText(null);

        if (eventId == null || eventType == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MISSING_FIELDS", "Webhook id and type are required");
        }

        // Idempotent replay protection
        if (webhookEventRepository.existsById(eventId)) {
            return Map.of("status", "already_processed", "event_id", eventId);
        }

        UUID orderId = orderIdStr != null ? UUID.fromString(orderIdStr) : null;

        if ("payment.succeeded".equals(eventType) && orderId != null) {
            Order order = orderRepository.findByIdForUpdate(orderId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found: " + orderId));
            order.setPaymentStatus(PaymentStatus.PAID);
            orderRepository.save(order);
        }

        webhookEventRepository.save(WebhookEvent.builder()
                .eventId(eventId)
                .eventType(eventType)
                .orderId(orderId)
                .build());

        return Map.of("status", "processed", "event_id", eventId);
    }
}