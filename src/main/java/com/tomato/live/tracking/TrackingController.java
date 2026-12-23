package com.tomato.live.tracking;

import com.tomato.live.order.Order;
import com.tomato.live.order.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class TrackingController {

    private final TrackingService trackingService;
    private final OrderService orderService;

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter trackOrder(@PathVariable UUID id) {
        Order order = orderService.getOrder(id);
        return trackingService.subscribe(id, order);
    }
}