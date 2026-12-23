package com.tomato.live.dispatch;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class DispatchProducer {

    public static final String QUEUE_KEY = "dispatch:queue";

    private final StringRedisTemplate redisTemplate;

    public void enqueueOrder(UUID orderId, int attempt) {
        String payload = orderId.toString() + ":" + attempt;
        redisTemplate.opsForList().leftPush(QUEUE_KEY, payload);
        log.info("Enqueued order {} for async dispatch (attempt {})", orderId, attempt);
    }
}