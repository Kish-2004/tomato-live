# Tomato Live — Order Dispatch & Live Tracking Backend

Production-grade food delivery dispatch and real-time tracking backend built with **Java 21**, **Spring Boot 3.4.1**, **PostgreSQL 16 (Flyway)**, and **Redis 7**.

Designed to handle **50,000 orders/day in a single city**: orders enter an async Redis queue when `READY`, nearest available riders are found via Redis `GEO`, double assignment is mathematically impossible via DB locks + partial unique index, customers track riders live over **Server-Sent Events (SSE)** with Haversine ETA, and AI Support answers strictly from real database tool calls.

---

## Live Links & Docs

- **OpenAPI / Swagger UI:** `/docs`
- **Health Check:** `/actuator/health`
- **Dispatch Latency Metrics (`p50 / p95 / p99`):** `/api/metrics/summary`
- **GitHub Repository:** `[https://github.com/Kish-2004/tomato-live](https://github.com/Kish-2004/tomato-live)`

*(Replace `<your-app>` once deployed on Render with `https://<your-app>[.onrender.com/docs](https://.onrender.com/docs)`)*

---

## Tech Stack

| Layer | Technology |
|---|---|
| **Backend** | Java 21, Spring Boot 3.4.1 (Web, Security, Data JPA, Validation, Actuator) |
| **Database** | PostgreSQL 16 + Flyway Migrations (`V1__init.sql`) |
| **Cache / Geo / Queue** | Redis 7 (`GEOADD`/`GEORADIUS`, 60s heartbeat TTL, List queue, fixed-window rate limiter) |
| **Realtime Tracking** | Server-Sent Events (`SseEmitter`) + Haversine ETA |
| **Security** | JWT (`jjwt`), Role-Based Access Control (RBAC), HMAC-SHA256 raw-body webhook verification |
| **AI Support** | Grounded DB tool calls (`OrderDataTools`) → Gemini API (`gemini-2.0-flash`) with deterministic fallback |
| **API Docs** | Springdoc OpenAPI (`/docs`) |
| **Testing** | JUnit 5, Spring Boot Test (`DispatchConcurrencyTest`), Python end-to-end simulator (`simulate.py`) |
| **Containerization** | Multi-stage Docker build (`maven:3.9.9-eclipse-temurin-21-alpine` → `eclipse-temurin:21-jre-alpine`) |

---

## Architecture Overview

```text
Customer ──► POST /api/orders (Idempotency-Key) ──► Spring Boot API ──► PostgreSQL 16
Payment  ──► POST /api/payments/webhook (HMAC)  ──►       │
                                                          ├──► READY order ──► Redis Queue (dispatch:queue)
Rider    ──► POST /api/riders/:id/location (5s) ──► Redis GEO (riders:geo + 60s alive TTL)
                                                          │
Async DispatchWorker ◄────────────────────────────────────┘
   ├── Finds nearest online rider (active_order_count < capacity)
   ├── Creates DispatchOffer (30s expiry)
   └── Retries with exponential backoff if no rider is free

Rider    ──► POST /api/riders/:id/offers/:offerId/accept ──► @Transactional SELECT ... FOR UPDATE
Customer ◄── GET  /api/orders/:id/track (SSE + ETA)      ◄── TrackingService
Customer ──► POST /api/support/ask                       ──► OrderDataTools ──► Gemini / Fallback
```

### How Concurrency & Safety Are Guaranteed
1. **Zero Double Assignment (Defense in Depth):**
   - `OfferController.acceptOffer` runs inside `@Transactional` with pessimistic row locks (`SELECT ... FOR UPDATE`) on `dispatch_offers`, `orders`, and `riders`.
   - PostgreSQL enforces a partial unique index: `uq_one_accepted_offer_per_order ON dispatch_offers(order_id) WHERE status = 'ACCEPTED'`.
   - Rider capacity is enforced both in code and at the DB level: `CHECK (active_order_count <= capacity)`.
2. **30-Second Offer Timeout:**
   - Accepting after `expires_at` marks the offer `EXPIRED` and returns `410 Gone`.
   - A scheduled sweep checks expired `PENDING` offers every 2 seconds and re-enqueues the order for the next nearest rider.
3. **High-Frequency Location Scaling (5s pings):**
   - Writes go straight to Redis `GEOADD riders:geo` in sub-millisecond time instead of hammering PostgreSQL.
   - Each ping refreshes a 60-second TTL key (`rider:alive:<id>`). Silent riders automatically go offline and are pruned from `riders:geo`.

---

## Feature Checklist

### Mandatory Requirements
- [x] **M1 — Auth & Roles:** JWT auth, `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` roles, Jakarta validation, consistent error JSON format (`GlobalExceptionHandler`), OpenAPI docs at `/docs`.
- [x] **M2 — Order State Machine & Idempotency:** Strict transitions (`PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`, `CANCELLED`). Duplicate `Idempotency-Key` returns the exact same order.
- [x] **M3 — Rider Locations:** Redis GEO (`riders:geo`) with 60-second TTL offline detection.
- [x] **M4 — Async Dispatch:** Redis list queue (`dispatch:queue`), background `DispatchWorker`, nearest-rider matching, 30s expiry, exponential backoff retry, zero double assignment.
- [x] **M5 — Live Tracking:** `GET /api/orders/:id/track` SSE stream pushing real-time status, rider coordinates, and Haversine ETA.
- [x] **M6 — Signed Payment Webhook:** Raw-body HMAC-SHA256 verification (`X-Signature: t=<ts>,v1=<hex>`), 5-minute timestamp tolerance, replay protection via `webhook_events`. Blocks `PLACED → ACCEPTED` until `payment_status == PAID`.
- [x] **M7 — AI Support:** `POST /api/support/ask` reads real DB facts via `OrderDataTools` (never invents statuses), classifies delay reasons for ops, uses Gemini API with deterministic fallback.

### Good to Have & Bonus
- [x] **G1 — Concurrency Race Test:** `DispatchConcurrencyTest` fires 10 parallel threads against the same order and verifies **exactly 1** succeeds.
- [x] **G2 — Simulator Script:** `simulator/simulate.py` runs end-to-end verification against local or live URLs.
- [x] **Bonus — Rate Limiting:** `RateLimitFilter` using Redis fixed-window counters (`429 Too Many Requests`).
- [x] **Observability:** `GET /api/metrics/summary` exposes dispatch latency percentiles (`p50`, `p95`, `p99`).

---

## API Contract & Automated Test Hooks

| Method & Endpoint | Purpose | Key Headers / Notes |
|---|---|---|
| `POST /api/eval/actors` | Create test riders, restaurants, customers | Enabled via `ENABLE_EVAL_HOOKS=true` |
| `POST /api/orders` | Create an order | `Authorization: Bearer <token>`, `Idempotency-Key` |
| `GET /api/orders/{id}` | Get order details | Returns `id`, `status`, `total`, `payment_status`, `assigned_rider_id` |
| `POST /api/orders/{id}/status` | Transition order status | Enforces FSM & requires `PAID` before `ACCEPTED` |
| `POST /api/payments/webhook` | Payment webhook | `X-Signature: t=<ts>,v1=<hex>` (`whsec_aiopen_r2_test`) |
| `POST /api/riders/{id}/location` | Rider 5s location ping | Writes to Redis GEO + refreshes 60s TTL |
| `GET /api/riders/{id}/offers` | Fetch pending offers | Returns `{"offers": [{"offer_id", "order_id"}]}` |
| `POST /api/riders/{id}/offers/{offerId}/accept` | Atomic offer accept | `410 Gone` if expired, `409 Conflict` if already assigned |
| `GET /api/orders/{id}/track` | Live SSE tracking stream | `text/event-stream` with status, coords, `eta_minutes` |
| `POST /api/support/ask` | Grounded AI support | Returns `answer`, `delay_reason`, `grounded`, `facts_used` |
| `GET /api/metrics/summary` | Dispatch latency metrics | Returns `p50 / p95 / p99` in milliseconds |

---

## Local Setup

### Prerequisites
- **Java 21**
- **Maven 3.9+**
- **Docker Desktop** (for local PostgreSQL 16 & Redis 7)
- **Python 3.10+** (optional, for running `simulator/simulate.py`)

### Run Locally
```bash
# 1. Start PostgreSQL (port 5435) and Redis (port 6379)
docker compose up -d

# 2. Run the Spring Boot application
mvn spring-boot:run
```

The API will be live at **`http://localhost:8080`** and Swagger UI at **`http://localhost:8080/docs`**.

---

## Environment Variables

See `.env.example` for the full template:

| Variable | Example / Default | Description |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5435/tomato_live` | PostgreSQL JDBC URL |
| `DB_USERNAME` | `tomato` | Database username |
| `DB_PASSWORD` | `tomato_dev_password` | Database password |
| `REDIS_HOST` | `localhost` | Redis host |
| `REDIS_PORT` | `6379` | Redis port |
| `REDIS_PASSWORD` | *(empty locally)* | Redis password (Upstash in prod) |
| `REDIS_SSL_ENABLED` | `false` (`true` for Upstash) | Enable TLS for Redis |
| `JWT_SECRET` | *(32+ char secret)* | Signing key for JWT tokens |
| `WEBHOOK_SECRET` | `whsec_aiopen_r2_test` | HMAC-SHA256 webhook verification secret |
| `ENABLE_EVAL_HOOKS` | `true` | Enables `POST /api/eval/actors` |
| `GEMINI_API_KEY` | *(optional)* | Gemini API key for AI Support (falls back deterministically if omitted) |

---

## Running Tests & Simulator

### 1. Java Unit & Integration Tests (`mvn test`)
```bash
mvn test
```
Verified **7/7 passing**:
- `OrderStateMachineTest` (2 tests) — legal & illegal FSM transitions
- `WebhookSignatureTest` (3 tests) — valid, forged, and expired HMAC signatures
- `DispatchConcurrencyTest` (1 test) — 10 parallel threads competing for the same order → exactly 1 winner
- `TomatoLiveApplicationTests` (1 test) — full Spring context & Flyway validation

### 2. End-to-End Python Verification (`simulate.py`)
```bash
# Against local server
python simulator/simulate.py http://localhost:8080

# Against deployed live server
python simulator/simulate.py https://<your-app>.onrender.com
```

---

## Database Schema (Flyway `V1__init.sql`)
- `actors` — `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`
- `riders` — capacity, `active_order_count`, online status, `last_ping_at` (`CHECK (active_order_count <= capacity)`)
- `orders` — status, `payment_status`, `total`, pickup/delivery coords, `@Version`
- `order_events` — immutable status audit log (used by AI Support)
- `idempotency_keys` — order creation deduplication
- `webhook_events` — processed payment webhook IDs (replay protection)
- `dispatch_offers` — offer status & 30s expiry (`uq_one_accepted_offer_per_order` partial unique index)

---

## AI Usage Log
- Used AI to scaffold Spring Boot boilerplate, Flyway migration SQL, OpenAPI configuration, and draft the initial `README.md` / `ARCHITECTURE.md` structure.
- Manually debugged Docker Desktop networking and port conflicts (PostgreSQL on port `5435`), verified database rows and Redis TTL expiry via `psql` and `redis-cli`, wired SSE updates into `OrderService` and `RiderController`, and validated concurrency safety and end-to-end flows with `mvn test` and `simulator/simulate.py`.

---

## Project Structure
```text
tomato-live/
├── pom.xml
├── Dockerfile
├── docker-compose.yml
├── .env.example
├── README.md
├── ARCHITECTURE.md
├── simulator/
│   └── simulate.py
└── src/
    ├── main/
    │   ├── resources/
    │   │   ├── application.yml
    │   │   ├── db/migration/V1__init.sql
    │   │   └── static/index.html
    │   └── java/com/tomato/live/
    │       ├── auth/         # M1: JWT, RBAC, Actor
    │       ├── common/       # ApiException, GlobalExceptionHandler, GeoUtils
    │       ├── config/       # Security, Redis, OpenAPI, RateLimitFilter
    │       ├── dispatch/     # M4: Async Queue, DispatchWorker, OfferController
    │       ├── eval/         # POST /api/eval/actors
    │       ├── metrics/      # p50/p95/p99 dispatch latency
    │       ├── order/        # M2: Order FSM, Idempotency, OrderService
    │       ├── payment/      # M6: Raw-body HMAC-SHA256 webhook
    │       ├── rider/        # M3: Redis GEO + 60s TTL LocationService
    │       ├── support/      # M7: OrderDataTools + AI Support
    │       └── tracking/     # M5: SseEmitter live tracking & ETA
    └── test/java/com/tomato/live/
        ├── DispatchConcurrencyTest.java
        ├── OrderStateMachineTest.java
        ├── TomatoLiveApplicationTests.java
        └── WebhookSignatureTest.java
```