package com.tomato.live.tracking;


import com.tomato.live.common.GeoUtils;
import com.tomato.live.order.Order;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Service
@RequiredArgsConstructor
public class TrackingService {

    private final RiderRepository riderRepository;
    private final Map<UUID, List<SseEmitter>> emittersByOrder = new ConcurrentHashMap<>();

    public SseEmitter subscribe(UUID orderId, Order initialOrder) {
        SseEmitter emitter = new SseEmitter(30 * 60 * 1000L); // 30 minutes
        emittersByOrder.computeIfAbsent(orderId, k -> new CopyOnWriteArrayList<>()).add(emitter);

        emitter.onCompletion(() -> removeEmitter(orderId, emitter));
        emitter.onTimeout(() -> removeEmitter(orderId, emitter));
        emitter.onError(e -> removeEmitter(orderId, emitter));

        // Send initial snapshot immediately
        sendEvent(emitter, "tracking_update", buildPayload(initialOrder, null, null));
        return emitter;
    }

    public void publishOrderUpdate(Order order) {
        List<SseEmitter> list = emittersByOrder.get(order.getId());
        if (list == null || list.isEmpty()) return;

        Double lat = null;
        Double lng = null;
        if (order.getAssignedRiderId() != null) {
            Rider rider = riderRepository.findById(order.getAssignedRiderId()).orElse(null);
            if (rider != null) {
                lat = rider.getLastLat();
                lng = rider.getLastLng();
            }
        }
        Map<String, Object> payload = buildPayload(order, lat, lng);
        for (SseEmitter emitter : list) {
            sendEvent(emitter, "tracking_update", payload);
        }
    }

    public void publishRiderLocation(UUID riderId, double lat, double lng, List<Order> activeOrders) {
        for (Order order : activeOrders) {
            List<SseEmitter> list = emittersByOrder.get(order.getId());
            if (list == null || list.isEmpty()) continue;
            Map<String, Object> payload = buildPayload(order, lat, lng);
            for (SseEmitter emitter : list) {
                sendEvent(emitter, "location_update", payload);
            }
        }
    }

    private Map<String, Object> buildPayload(Order order, Double riderLat, Double riderLng) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order_id", order.getId().toString());
        payload.put("status", order.getStatus().name());
        payload.put("rider_id", order.getAssignedRiderId() != null ? order.getAssignedRiderId().toString() : null);

        if (riderLat != null && riderLng != null) {
            payload.put("rider_lat", riderLat);
            payload.put("rider_lng", riderLng);
            int etaMin = GeoUtils.estimateEtaMinutes(riderLat, riderLng, order.getDeliveryLat(), order.getDeliveryLng());
            payload.put("eta_minutes", etaMin);
        } else {
            int etaMin = GeoUtils.estimateEtaMinutes(order.getPickupLat(), order.getPickupLng(), order.getDeliveryLat(), order.getDeliveryLng());
            payload.put("eta_minutes", etaMin + 5);
        }

        payload.put("timestamp", Instant.now().toString());
        return payload;
    }

    private void sendEvent(SseEmitter emitter, String name, Map<String, Object> data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
        } catch (IOException e) {
            emitter.complete();
        }
    }

    private void removeEmitter(UUID orderId, SseEmitter emitter) {
        List<SseEmitter> list = emittersByOrder.get(orderId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                emittersByOrder.remove(orderId);
            }
        }
    }
}