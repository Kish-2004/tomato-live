package com.tomato.live.dispatch;


import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.LocationService;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class DispatchWorker {

    private final StringRedisTemplate redisTemplate;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final DispatchOfferRepository offerRepository;
    private final LocationService locationService;
    private final DispatchProducer dispatchProducer;

    @Value("${tomato.dispatch.radius-km:10.0}")
    private double radiusKm;

    @Value("${tomato.dispatch.offer-timeout-seconds:30}")
    private long offerTimeoutSeconds;

    @Value("${tomato.dispatch.max-retries:5}")
    private int maxRetries;

    @Scheduled(fixedDelay = 500)
    public void processQueue() {
        for (int i = 0; i < 10; i++) {
            String raw = redisTemplate.opsForList().rightPop(DispatchProducer.QUEUE_KEY);
            if (raw == null) break;

            try {
                String[] parts = raw.split(":");
                UUID orderId = UUID.fromString(parts[0]);
                int attempt = parts.length > 1 ? Integer.parseInt(parts[1]) : 1;
                dispatchOrder(orderId, attempt);
            } catch (Exception e) {
                log.error("Error dispatching payload {}: {}", raw, e.getMessage());
            }
        }
    }

    @Transactional
    public void dispatchOrder(UUID orderId, int attempt) {
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
            return;
        }

        // Skip if there is already an active PENDING or ACCEPTED offer
        if (offerRepository.existsByOrderIdAndStatusIn(orderId, List.of(OfferStatus.PENDING, OfferStatus.ACCEPTED))) {
            return;
        }

        Set<UUID> alreadyTried = offerRepository.findByOrderId(orderId).stream()
                .map(DispatchOffer::getRiderId)
                .collect(Collectors.toSet());

        List<UUID> nearbyRiders = locationService.findNearestOnlineRiders(
                order.getPickupLat(), order.getPickupLng(), radiusKm);

        for (UUID riderId : nearbyRiders) {
            if (alreadyTried.contains(riderId)) continue;

            Rider rider = riderRepository.findById(riderId).orElse(null);
            if (rider == null || !rider.isOnline()) continue;
            if (rider.getActiveOrderCount() >= rider.getCapacity()) continue;

            DispatchOffer offer = offerRepository.save(DispatchOffer.builder()
                    .orderId(orderId)
                    .riderId(riderId)
                    .status(OfferStatus.PENDING)
                    .expiresAt(Instant.now().plusSeconds(offerTimeoutSeconds))
                    .build());

            log.info("Offered order {} to rider {} (offerId={}, expiresAt={})",
                    orderId, riderId, offer.getId(), offer.getExpiresAt());
            return;
        }

        // No rider available yet -> exponential backoff retry
        if (attempt < maxRetries) {
            long delayMs = (long) Math.pow(2, attempt) * 1000L;
            log.warn("No free rider for order {} (attempt {}/{}). Retrying in {}ms",
                    orderId, attempt, maxRetries, delayMs);
            new Thread(() -> {
                try {
                    Thread.sleep(delayMs);
                    dispatchProducer.enqueueOrder(orderId, attempt + 1);
                } catch (InterruptedException ignored) {}
            }).start();
        } else {
            order.setDelayReason("NO_RIDER_AVAILABLE");
            orderRepository.save(order);
            log.error("Max dispatch retries reached for order {}", orderId);
        }
    }

    @Scheduled(fixedDelay = 2000)
    @Transactional
    public void expireTimedOutOffers() {
        List<DispatchOffer> expired = offerRepository.findByStatusAndExpiresAtBefore(
                OfferStatus.PENDING, Instant.now());
        for (DispatchOffer offer : expired) {
            offer.setStatus(OfferStatus.EXPIRED);
            offerRepository.save(offer);
            log.info("Offer {} expired for order {}. Re-enqueuing...", offer.getId(), offer.getOrderId());
            dispatchProducer.enqueueOrder(offer.getOrderId(), 1);
        }
    }
}