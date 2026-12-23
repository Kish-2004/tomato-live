package com.tomato.live.rider;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "riders")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Rider {

    @Id
    @Column(name = "actor_id")
    private UUID actorId;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "active_order_count", nullable = false)
    private int activeOrderCount;

    @Column(name = "is_online", nullable = false)
    private boolean isOnline;

    @Column(name = "last_lat")
    private Double lastLat;

    @Column(name = "last_lng")
    private Double lastLng;

    @Column(name = "last_ping_at")
    private Instant lastPingAt;

    @Version
    private long version;
}