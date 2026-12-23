package com.tomato.live.rider;


import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.*;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class LocationService {

    public static final String GEO_KEY = "riders:geo";
    private static final String ALIVE_PREFIX = "rider:alive:";

    private final StringRedisTemplate redisTemplate;
    private final RiderRepository riderRepository;

    @Value("${tomato.dispatch.rider-offline-seconds:60}")
    private long offlineSeconds;

    @Transactional
    public void recordPing(UUID riderId, double lat, double lng) {
        // 1. Sub-millisecond write to Redis GEO
        redisTemplate.opsForGeo().add(GEO_KEY, new Point(lng, lat), riderId.toString());
        // 2. Heartbeat TTL (60s)
        redisTemplate.opsForValue().set(ALIVE_PREFIX + riderId, "1", Duration.ofSeconds(offlineSeconds));

        // 3. Update DB rider state (last ping + online flag)
        riderRepository.findById(riderId).ifPresent(rider -> {
            rider.setLastLat(lat);
            rider.setLastLng(lng);
            rider.setLastPingAt(Instant.now());
            rider.setOnline(true);
            riderRepository.save(rider);
        });
    }

    public List<UUID> findNearestOnlineRiders(double lat, double lng, double radiusKm) {
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = redisTemplate.opsForGeo().radius(
                GEO_KEY,
                new Circle(new Point(lng, lat), new Distance(radiusKm, Metrics.KILOMETERS)),
                RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                        .sortAscending()
                        .limit(50)
        );

        List<UUID> nearby = new ArrayList<>();
        if (results == null) return nearby;

        for (GeoResult<RedisGeoCommands.GeoLocation<String>> res : results) {
            String idStr = res.getContent().getName();
            Boolean alive = redisTemplate.hasKey(ALIVE_PREFIX + idStr);
            if (Boolean.TRUE.equals(alive)) {
                nearby.add(UUID.fromString(idStr));
            }
        }
        return nearby;
    }

    @Scheduled(fixedDelay = 15000)
    @Transactional
    public void markSilentRidersOffline() {
        Instant cutoff = Instant.now().minusSeconds(offlineSeconds);
        List<Rider> stale = riderRepository.findByIsOnlineTrueAndLastPingAtBefore(cutoff);
        for (Rider rider : stale) {
            rider.setOnline(false);
            riderRepository.save(rider);
            redisTemplate.opsForGeo().remove(GEO_KEY, rider.getActorId().toString());
            log.info("Marked silent rider {} offline (no ping since {})", rider.getActorId(), rider.getLastPingAt());
        }
    }
}