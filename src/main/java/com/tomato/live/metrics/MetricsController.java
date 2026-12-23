package com.tomato.live.metrics;


import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/metrics")
@RequiredArgsConstructor
public class MetricsController {

    private final DispatchMetrics dispatchMetrics;

    @GetMapping("/summary")
    public Map<String, Object> summary() {
        return Map.of(
                "dispatch_samples", dispatchMetrics.sampleCount(),
                "dispatch_latency_p50_ms", dispatchMetrics.percentile(50),
                "dispatch_latency_p95_ms", dispatchMetrics.percentile(95),
                "dispatch_latency_p99_ms", dispatchMetrics.percentile(99)
        );
    }
}