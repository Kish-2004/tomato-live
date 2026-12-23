# Tomato Live — Architecture & Walkthrough Notes

## 1. System Architecture

Tomato Live is a modular Spring Boot 3.4.1 (Java 21) backend engineered for **50,000 orders/day** in a single city, decoupling high-frequency location ingestion and asynchronous dispatch from the core transactional PostgreSQL store.

```mermaid
flowchart LR
    C[Customer] -->|POST /api/orders\nIdempotency-Key| API[Spring Boot API\n+ RateLimitFilter]
    P[Payment Provider] -->|POST /api/payments/webhook\nHMAC-SHA256| API
    R[Rider\n5s ping] -->|POST /api/riders/:id/location| GEO[(Redis GEO\nriders:geo + 60s TTL)]

    API -->|Persist order/events\nACID locks| DB[(PostgreSQL 16\nFlyway)]
    API -->|Enqueue READY order| Q[(Redis List\ndispatch:queue)]

    Q --> W[Async DispatchWorker\nScheduled poll]
    W -->|GEORADIUS\nnearest online| GEO
    W -->|Create 30s Offer| DB
    W -->|Backoff retry if none free| Q

    R -->|GET /offers & POST /accept| DB
    API -->|SseEmitter + Haversine ETA| C
    API -->|POST /api/support/ask| AI[OrderDataTools\n→ Gemini / Fallback]
    AI -->|Read real facts| DB
```

---

## 2. Core Data Model & Database Invariants (PostgreSQL 16)

Managed via Flyway (`src/main/resources/db/migration/V1__init.sql`).

| Table | Purpose | Key Constraints / Safety Invariants |
|---|---|---|
| `actors` | Stores `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` identities | `id` (UUID PK), unique `email` |
| `riders` | Tracks rider availability & load | `actor_id` (PK), `CHECK (active_order_count <= capacity)`, `version` (optimistic lock) |
| `orders` | Core order state, payment status, coordinates | `id` (UUID PK), `status`, `payment_status`, `total`, `version` (`@Version`) |
| `order_events` | Immutable audit log of every state transition | Feeds `OrderDataTools` for grounded AI Support timelines |
| `idempotency_keys` | Deduplicates `POST /api/orders` retries | `idempotency_key` (PK) → maps to original `order_id` |
| `webhook_events` | Replay protection for payment webhooks | `event_id` (PK) → duplicate events return `already_processed` |
| `dispatch_offers` | Tracks rider offers and 30s expiry window | **Partial unique index:** `uq_one_accepted_offer_per_order ON dispatch_offers(order_id) WHERE status = 'ACCEPTED'` |

---

## 3. Concurrency & Safety Mechanisms

### A. How Double Assignment Is Prevented (Defense in Depth)
1. **Application & Row-Level Locking:** `OfferController.acceptOffer` executes inside `@Transactional` and acquires pessimistic write locks (`SELECT ... FOR UPDATE`) on `dispatch_offers`, `orders`, and `riders` before verifying:
   - `offer.status == PENDING` and not expired
   - `order.assigned_rider_id == null`
   - `rider.active_order_count < rider.capacity`
2. **Database Invariant:** Even under extreme parallel load, PostgreSQL enforces:
   - `uq_one_accepted_offer_per_order` (partial unique index on `order_id WHERE status = 'ACCEPTED'`)
   - `CHECK (active_order_count <= capacity)`
   If two threads race, exactly one commits (`200 OK`) and the other receives `409 Conflict`.
3. **Verification:** Verified by `DispatchConcurrencyTest` (10 concurrent threads competing for the same order → **1 winner, 0 double assignments**).

### B. What Happens When a Rider Accepts After the 30-Second Timeout
- `OfferController.acceptOffer` checks `Instant.now().isAfter(offer.getExpiresAt())`. If expired, it updates the offer status to `EXPIRED` and returns **`410 Gone`**.
- `DispatchWorker.expireTimedOutOffers()` sweeps expired `PENDING` offers every 2 seconds, marks them `EXPIRED`, and re-enqueues the `order_id` onto `dispatch:queue` so the order automatically moves to the next nearest available rider.

### C. How High-Frequency Location Writes Scale (Every 5s)
- Rider pings (`POST /api/riders/:id/location`) hit **Redis GEO (`GEOADD riders:geo`)** in sub-millisecond time instead of hammering PostgreSQL with spatial index updates.
- Each ping refreshes a **60-second TTL key (`rider:alive:<id>`)**.
- If a rider goes silent for >60 seconds, the TTL expires; `LocationService.markSilentRidersOffline()` removes them from `riders:geo` and marks `is_online = false` in PostgreSQL.

---

## 4. Async Dispatch & State Machine

- **Strict Order FSM:**
  `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` (plus `CANCELLED` from `PLACED`, `ACCEPTED`, or `READY`).
  - Illegal transitions (e.g., `PLACED → DELIVERED`) return `409 Conflict`.
  - `PLACED → ACCEPTED` is blocked unless `payment_status == PAID`.
- **Non-Blocking Dispatch:** Transitioning to `READY` only pushes `<orderId>:<attempt>` to Redis `dispatch:queue`. Dispatch matching never runs inside the HTTP request thread.
- **Retry with Exponential Backoff:** If no eligible rider is online/free within the search radius, `DispatchWorker` retries with exponential backoff up to `max-retries`, then flags `delay_reason = NO_RIDER_AVAILABLE`.
- **Observability:** `GET /api/metrics/summary` reports live `p50 / p95 / p99` dispatch latency percentiles.

---

## 5. Security, Realtime Tracking & AI Support

- **JWT & RBAC (M1):** Stateless JWT authentication (`JwtService`) with role checks and a single consistent error format (`GlobalExceptionHandler`).
- **Rate Limiting (Bonus):** `RateLimitFilter` enforces Redis fixed-window rate limits per client IP and returns `429 Too Many Requests` when exceeded.
- **Signed Webhooks (M6):** `HmacVerifier` verifies `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>` against the **raw request body bytes** using constant-time comparison (`MessageDigest.isEqual`), rejecting forged signatures (`401`), timestamps outside 5 minutes (`401`), and replayed `event_id`s.
- **SSE Live Tracking (M5):** `GET /api/orders/:id/track` streams real-time status changes, rider coordinates, and Haversine ETA updates via `SseEmitter`.
- **Grounded AI Support (M7):** `POST /api/support/ask` always queries PostgreSQL first via `OrderDataTools` (order details, immutable `order_events` timeline, expired offers, rider online state) and passes the factual JSON to Gemini (`gemini-2.0-flash`) with a strict zero-hallucination prompt—plus a deterministic template fallback when no API key is configured.

---

## 6. Key Design Trade-Offs

| Choice | Why Chosen | Production Next Step (10x Scale) |
|---|---|---|
| **Modular Monolith** | Clean module boundaries (`order`, `dispatch`, `rider`, `tracking`, `payment`, `support`) with zero distributed transaction overhead for a single deployable. | Split `DispatchWorker` and `TrackingGateway` into independently scaled services connected via Kafka/Redis Streams. |
| **Redis List Queue** | Simple, fast, zero extra infra needed for async dispatch. | Move to Redis Streams / Kafka with consumer groups and dead-letter queues (DLQ) for multi-instance durability. |
| **In-Memory `SseEmitter` Registry** | Low-latency push for single-instance deployment. | Back with Redis Pub/Sub so any API instance can push updates to any customer's open SSE connection. |
| **Haversine ETA** | Fast, deterministic, zero external API cost. | Integrate OSRM/Mapbox routing matrix for traffic-aware ETAs. |