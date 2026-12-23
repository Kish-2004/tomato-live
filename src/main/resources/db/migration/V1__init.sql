-- Actors (customer, restaurant, rider, admin)
CREATE TABLE actors (
    id          UUID PRIMARY KEY,
    role        VARCHAR(20) NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    name        VARCHAR(120) NOT NULL,
    email       VARCHAR(160) UNIQUE,
    password_hash VARCHAR(255),
    lat         DOUBLE PRECISION,
    lng         DOUBLE PRECISION,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Riders (with capacity safety constraint)
CREATE TABLE riders (
    actor_id           UUID PRIMARY KEY REFERENCES actors(id) ON DELETE CASCADE,
    capacity           INT NOT NULL DEFAULT 2 CHECK (capacity >= 1),
    active_order_count INT NOT NULL DEFAULT 0 CHECK (active_order_count >= 0),
    is_online          BOOLEAN NOT NULL DEFAULT FALSE,
    last_lat           DOUBLE PRECISION,
    last_lng           DOUBLE PRECISION,
    last_ping_at       TIMESTAMPTZ,
    version            BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_rider_capacity CHECK (active_order_count <= capacity)
);

-- Orders
CREATE TABLE orders (
    id                UUID PRIMARY KEY,
    customer_id       UUID NOT NULL REFERENCES actors(id),
    restaurant_id     UUID NOT NULL REFERENCES actors(id),
    assigned_rider_id UUID REFERENCES riders(actor_id),
    status            VARCHAR(24) NOT NULL CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    payment_status    VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (payment_status IN ('PENDING', 'PAID', 'FAILED')),
    total             NUMERIC(10, 2) NOT NULL CHECK (total >= 0),
    pickup_lat        DOUBLE PRECISION NOT NULL,
    pickup_lng        DOUBLE PRECISION NOT NULL,
    delivery_lat      DOUBLE PRECISION NOT NULL,
    delivery_lng      DOUBLE PRECISION NOT NULL,
    ready_at          TIMESTAMPTZ,
    assigned_at       TIMESTAMPTZ,
    picked_up_at      TIMESTAMPTZ,
    delivered_at      TIMESTAMPTZ,
    delay_reason      VARCHAR(60),
    version           BIGINT NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_orders_status ON orders(status);
CREATE INDEX idx_orders_customer ON orders(customer_id);
CREATE INDEX idx_orders_rider ON orders(assigned_rider_id);

-- Order state audit trail (feeds AI Support tool calls)
CREATE TABLE order_events (
    id          BIGSERIAL PRIMARY KEY,
    order_id    UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    from_status VARCHAR(24),
    to_status   VARCHAR(24) NOT NULL,
    actor_id    UUID,
    reason      TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_order_events_order ON order_events(order_id, created_at);

-- Idempotency keys for POST /api/orders
CREATE TABLE idempotency_keys (
    idempotency_key VARCHAR(128) PRIMARY KEY,
    order_id        UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Payment webhook replay protection
CREATE TABLE webhook_events (
    event_id     VARCHAR(128) PRIMARY KEY,
    event_type   VARCHAR(64) NOT NULL,
    order_id     UUID,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Dispatch offers (with partial unique index preventing double assignment!)
CREATE TABLE dispatch_offers (
    id         UUID PRIMARY KEY,
    order_id   UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    rider_id   UUID NOT NULL REFERENCES riders(actor_id) ON DELETE CASCADE,
    status     VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REJECTED')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_dispatch_offers_rider_pending ON dispatch_offers(rider_id, status, expires_at);
CREATE INDEX idx_dispatch_offers_order ON dispatch_offers(order_id, status);

-- Mathematical guarantee: an order can NEVER have more than one ACCEPTED offer
CREATE UNIQUE INDEX uq_one_accepted_offer_per_order
    ON dispatch_offers(order_id)
    WHERE status = 'ACCEPTED';