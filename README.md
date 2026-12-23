<div align="center">

# 🍅 Tomato Live
### High-Concurrency Order Dispatch & Live Tracking Backend

![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.1-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?style=for-the-badge&logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-7-DC382D?style=for-the-badge&logo=redis&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Ready-2496ED?style=for-the-badge&logo=docker&logoColor=white)
![Tests](https://img.shields.io/badge/Tests-7%2F7%20Passing-16A34A?style=for-the-badge)

**Engineered for 50,000 orders/day in a single city** — asynchronous Redis dispatch, sub-millisecond `GEO` location pings, mathematically guaranteed zero double assignment, live Server-Sent Events (SSE) tracking with Haversine ETA, HMAC-SHA256 payment webhooks, and grounded AI support.

[🚀 Live API](https://tomato-live-rloc.onrender.com) · [📖 OpenAPI / Swagger Docs](https://tomato-live-rloc.onrender.com/docs) · [💚 Health Check](https://tomato-live-rloc.onrender.com/actuator/health) · [🏗️ Architecture](./ARCHITECTURE.md)

</div>

---

## 🌐 Live Deployment & Endpoints

| Resource | URL | Notes |
|---|---|---|
| **Live API & Status Page** | https://tomato-live-rloc.onrender.com | Hosted on Render (Docker) |
| **Swagger / OpenAPI Docs** | https://tomato-live-rloc.onrender.com/docs | Interactive API explorer |
| **Health Check** | https://tomato-live-rloc.onrender.com/actuator/health | Liveness & readiness probes |
| **Dispatch Metrics** | https://tomato-live-rloc.onrender.com/api/metrics/summary | `p50 / p95 / p99` latency *(JWT required)* |
| **GitHub Repository** | https://github.com/Kish-2004/tomato-live | Public repository |

> **Note:** Render's free tier may take ~30–50 seconds to wake up after inactivity. Hit `/actuator/health` once to warm it up before running load tests.

---

## 🏗️ System Architecture

```text
Customer ──► POST /api/orders (Idempotency-Key) ──► Spring Boot API ──► PostgreSQL 16 (Flyway)
Payment  ──► POST /api/payments/webhook (HMAC)  ──►       │
                                                          ├──► READY order ──► Redis Queue (dispatch:queue)
Rider    ──► POST /api/riders/:id/location (5s) ──► Redis GEO (riders:geo + 60s alive TTL)
                                                          │
Async DispatchWorker ◄────────────────────────────────────┘
   ├── Queries nearest online rider (active_order_count < capacity)
   ├── Creates DispatchOffer with 30s expiry
   └── Retries with exponential backoff if no rider is free

Rider    ──► POST /api/riders/:id/offers/:offerId/accept ──► @Transactional SELECT ... FOR UPDATE
Customer ◄── GET  /api/orders/:id/track (SSE + ETA)      ◄── TrackingService
Customer ──► POST /api/support/ask                       ──► OrderDataTools ──► Gemini / Fallback
```

### 🛡️ Why This Backend Is Safe Under Concurrency
1. **Zero Double Assignment (Defense in Depth):**
   - `OfferController.acceptOffer` runs inside `@Transactional` with pessimistic row locks (`SELECT ... FOR UPDATE`) on `dispatch_offers`, `orders`, and `riders`.
   - PostgreSQL enforces a **partial unique index**: `uq_one_accepted_offer_per_order ON dispatch_offers(order_id) WHERE status = 'ACCEPTED'`.
   - Rider capacity is enforced both in application logic and via DB constraint: `CHECK (active_order_count <= capacity)`.
2. **30-Second Offer Timeout:**
   - Accepting after `expires_at` marks the offer `EXPIRED` and returns **`410 Gone`**.
   - A scheduled sweep checks expired `PENDING` offers every 2 seconds and re-enqueues the order for the next nearest available rider.
3. **High-Frequency Location Scaling (5s pings):**
   - Pings write directly to **Redis `GEOADD riders:geo`** in sub-millisecond time instead of hammering PostgreSQL.
   - Each ping refreshes a **60-second TTL key (`rider:alive:<id>`)**. Silent riders automatically drop offline and are pruned from `riders:geo`.

---

## ✅ Feature Checklist

### Core Mandatory Requirements
- [x] **M1 — Auth & Roles:** Stateless JWT (`jjwt`), RBAC (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), Jakarta validation, unified error JSON (`GlobalExceptionHandler`), OpenAPI docs at `/docs`.
- [x] **M2 — Order State Machine & Idempotency:** Strict transitions (`PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`, plus `CANCELLED`). Duplicate `Idempotency-Key` returns the exact original order.
- [x] **M3 — Rider Locations:** Redis GEO (`riders:geo`) with 60-second heartbeat TTL auto-offline detection.
- [x] **M4 — Async Dispatch:** Redis list queue (`dispatch:queue`), background `DispatchWorker`, nearest-rider matching, 30s expiry, exponential backoff retry, zero double assignment.
- [x] **M5 — Live Tracking:** `GET /api/orders/:id/track` SSE stream pushing real-time status changes, rider coordinates, and Haversine ETA.
- [x] **M6 — Signed Payment Webhook:** Raw-body HMAC-SHA256 verification (`X-Signature: t=<ts>,v1=<hex>`), 5-minute timestamp tolerance, replay protection via `webhook_events`. Blocks `PLACED → ACCEPTED` until `payment_status == PAID`.
- [x] **M7 — AI Support:** `POST /api/support/ask` queries real PostgreSQL facts via `OrderDataTools` (never hallucinates statuses), classifies delay reasons for ops, uses Gemini API with deterministic fallback.

### Good to Have & Bonus
- [x] **G1 — Concurrency Race Test:** `DispatchConcurrencyTest` fires 10 parallel threads competing for the same order and asserts **exactly 1 winner**.
- [x] **G2 — End-to-End Simulator:** `simulator/simulate.py` verifies the complete lifecycle against local or live cloud deployments (with a 15s polling loop for cloud latency).
- [x] **Bonus — Rate Limiting:** `RateLimitFilter` using Redis fixed-window counters (`429 Too Many Requests`).
- [x] **Observability:** `GET /api/metrics/summary` exposes live `p50`, `p95`, and `p99` dispatch latency percentiles.

---

## 📡 API Contract & Test Hooks

| Method | Endpoint | Description | Notes |
|---|---|---|---|
| `POST` | `/api/eval/actors` | Provision test riders, restaurants, customers | Controlled by `ENABLE_EVAL_HOOKS=true` |
| `POST` | `/api/orders` | Create an order | Requires `Bearer <token>` & `Idempotency-Key` |
| `GET` | `/api/orders/{id}` | Fetch order state | Returns `id`, `status`, `total`, `payment_status`, `assigned_rider_id` |
| `POST` | `/api/orders/{id}/status` | Transition order status | Enforces FSM & requires `PAID` before `ACCEPTED` |
| `POST` | `/api/payments/webhook` | Payment webhook | `X-Signature: t=<ts>,v1=<hex>` (`whsec_aiopen_r2_test`) |
| `POST` | `/api/riders/{id}/location` | Rider 5s location ping | Updates Redis GEO + refreshes 60s TTL |
| `GET` | `/api/riders/{id}/offers` | Poll pending offers | Returns `{"offers": [{"offer_id", "order_id"}]}` |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Atomic offer accept | `410 Gone` if expired · `409 Conflict` if already assigned |
| `GET` | `/api/orders/{id}/track` | Live SSE tracking stream | `text/event-stream` with status, coords, `eta_minutes` |
| `POST` | `/api/support/ask` | Grounded AI support | Returns `answer`, `delay_reason`, `grounded`, `facts_used` |
| `GET` | `/api/metrics/summary` | Dispatch latency metrics | Returns `p50 / p95 / p99` in ms *(JWT required)* |

---

## 🧪 Verification & Test Results

### 1. Live Cloud Verification (`simulate.py`)
```bash
python simulator/simulate.py [https://tomato-live-rloc.onrender.com](https://tomato-live-rloc.onrender.com)
```
Verified **all 8/8 checks passing live** against Render + Neon PostgreSQL + Upstash Redis:
- `[PASS]` Eval actors created (5 riders, 2 restaurants, 5 customers)
- `[PASS]` M3 Rider locations pinged to Redis GEO
- `[PASS]` M2 Idempotent order creation (duplicate `Idempotency-Key` returns same order ID)
- `[PASS]` M2/M6 Unpaid `ACCEPTED` & illegal `PLACED → DELIVERED` rejected (`409`)
- `[PASS]` M6 Forged webhook rejected (`401`), valid processed, replay ignored
- `[PASS]` M4 Async dispatch offer accepted atomically
- `[PASS]` M7 AI Support grounded answer (`ON_TRACK`)
- `[PASS]` Metrics `p50 / p95 / p99` endpoint verified

### 2. Automated JUnit Tests (`mvn test`)
```bash
mvn test
```
Verified **7/7 tests passing (`BUILD SUCCESS`)**:
- `OrderStateMachineTest` (2) — legal & illegal FSM transitions
- `WebhookSignatureTest` (3) — valid, forged, and expired HMAC signatures
- `DispatchConcurrencyTest` (1) — 10 concurrent threads racing for 1 order → exactly 1 winner
- `TomatoLiveApplicationTests` (1) — Spring context & Flyway schema validation

---

## 🚀 Local Quick Start

### Prerequisites
- **Java 21** · **Maven 3.9+** · **Docker Desktop** · **Python 3.10+** *(for `simulate.py`)*

```bash
# 1. Start PostgreSQL 16 (port 5435) and Redis 7 (port 6379)
docker compose up -d

# 2. Run the Spring Boot application
mvn spring-boot:run
```

Open **`http://localhost:8080/docs`** for Swagger UI, or run:
```bash
python simulator/simulate.py http://localhost:8080
```

---

## ⚙️ Environment Variables

| Variable | Local Default | Production / Notes |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5435/tomato_live` | Neon PostgreSQL JDBC URL (`?sslmode=require`) |
| `DB_USERNAME` | `tomato` | Database username |
| `DB_PASSWORD` | `tomato_dev_password` | Database password |
| `REDIS_HOST` | `localhost` | Upstash Redis endpoint |
| `REDIS_PORT` | `6379` | Redis port |
| `REDIS_PASSWORD` | *(empty)* | Upstash Redis password |
| `REDIS_SSL_ENABLED` | `false` | Set `true` for Upstash TLS |
| `JWT_SECRET` | *(32+ char secret)* | Signing key for JWT tokens |
| `WEBHOOK_SECRET` | `whsec_aiopen_r2_test` | HMAC-SHA256 webhook verification secret |
| `ENABLE_EVAL_HOOKS` | `true` | Enables `POST /api/eval/actors` |
| `GEMINI_API_KEY` | *(optional)* | Falls back deterministically if omitted |

---

## 🗄️ Database Schema (Flyway `V1__init.sql`)

| Table | Purpose |
|---|---|
| `actors` | `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` identities |
| `riders` | Capacity, `active_order_count`, online status, `last_ping_at` (`CHECK (active_order_count <= capacity)`) |
| `orders` | Status, `payment_status`, `total`, pickup/delivery coordinates, `@Version` |
| `order_events` | Immutable state transition audit log (feeds AI Support timeline) |
| `idempotency_keys` | Deduplicates `POST /api/orders` retries |
| `webhook_events` | Processed payment webhook IDs (replay protection) |
| `dispatch_offers` | Rider offers & 30s expiry (`uq_one_accepted_offer_per_order` partial unique index) |

---

## 📁 Project Structure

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

---

## 🤖 AI Usage Log
- Used AI to scaffold Spring Boot boilerplate, Flyway migration SQL, OpenAPI configuration, and draft the initial `README.md` / `ARCHITECTURE.md` structure.
- Manually debugged Docker Desktop networking and port conflicts (`5435`), verified database constraints and Redis TTL expiry via `psql` and `redis-cli`, configured Neon PostgreSQL + Upstash Redis + Render deployment, refined `simulate.py` for cloud latency polling, and validated all 7 JUnit tests and 8/8 live cloud checks.