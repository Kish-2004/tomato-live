package com.tomato.live.metrics;


import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class DispatchMetrics {

    private final List<Long> latencySamplesMs = new CopyOnWriteArrayList<>();

    public void recordDispatchLatencyMs(long ms) {
        if (latencySamplesMs.size() > 5000) {
            latencySamplesMs.remove(0);
        }
        latencySamplesMs.add(ms);
    }

    public long percentile(double p) {
        if (latencySamplesMs.isEmpty()) return 0L;
        List<Long> sorted = new ArrayList<>(latencySamplesMs);
        Collections.sort(sorted);
        int idx = (int) Math.ceil((p / 100.0) * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }

    public int sampleCount() {
        return latencySamplesMs.size();
    }
}