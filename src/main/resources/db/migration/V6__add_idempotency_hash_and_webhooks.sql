ALTER TABLE orders ADD COLUMN request_hash VARCHAR(64);

CREATE INDEX idx_orders_user_status_date ON orders(user_id, status, order_date DESC);

CREATE TABLE webhook_endpoints (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    url VARCHAR(500) NOT NULL,
    signing_secret VARCHAR(128) NOT NULL,
    subscribed_events VARCHAR(500) NOT NULL DEFAULT '*',
    active BOOLEAN NOT NULL DEFAULT TRUE,
    consecutive_failures INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_webhook_endpoints_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE webhook_deliveries (
    id UUID PRIMARY KEY,
    endpoint_id BIGINT NOT NULL,
    event_id UUID NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    last_http_status INTEGER,
    last_error TEXT,
    next_attempt_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivered_at TIMESTAMP,
    CONSTRAINT fk_webhook_deliveries_endpoint FOREIGN KEY (endpoint_id) REFERENCES webhook_endpoints(id) ON DELETE CASCADE,
    CONSTRAINT uq_webhook_delivery_endpoint_event UNIQUE (endpoint_id, event_id)
);

CREATE INDEX idx_webhook_endpoints_user_active ON webhook_endpoints(user_id, active);
CREATE INDEX idx_webhook_deliveries_pending
    ON webhook_deliveries(status, next_attempt_at, created_at)
    WHERE status = 'PENDING';
