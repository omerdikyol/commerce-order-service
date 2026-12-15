ALTER TABLE products ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE ledger_accounts ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE INDEX idx_orders_status_updated_at ON orders(status, updated_at);

CREATE TABLE payments (
    id BIGSERIAL PRIMARY KEY,
    order_id BIGINT NOT NULL UNIQUE,
    user_id BIGINT NOT NULL,
    status VARCHAR(30) NOT NULL,
    authorized_amount NUMERIC(19,2) NOT NULL,
    captured_amount NUMERIC(19,2) NOT NULL DEFAULT 0.00,
    refunded_amount NUMERIC(19,2) NOT NULL DEFAULT 0.00,
    currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    auth_ledger_tx_id BIGINT,
    capture_ledger_tx_id BIGINT,
    failure_reason VARCHAR(255),
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_payments_order FOREIGN KEY (order_id) REFERENCES orders(id),
    CONSTRAINT fk_payments_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_payments_auth_tx FOREIGN KEY (auth_ledger_tx_id) REFERENCES ledger_transactions(id),
    CONSTRAINT fk_payments_capture_tx FOREIGN KEY (capture_ledger_tx_id) REFERENCES ledger_transactions(id),
    CONSTRAINT chk_payments_amounts CHECK (
        authorized_amount >= 0
        AND captured_amount >= 0
        AND refunded_amount >= 0
        AND refunded_amount <= captured_amount
    )
);

CREATE TABLE payment_refunds (
    id BIGSERIAL PRIMARY KEY,
    payment_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL UNIQUE,
    amount NUMERIC(19,2) NOT NULL,
    reason VARCHAR(255),
    ledger_tx_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_payment_refunds_payment FOREIGN KEY (payment_id) REFERENCES payments(id),
    CONSTRAINT fk_payment_refunds_tx FOREIGN KEY (ledger_tx_id) REFERENCES ledger_transactions(id),
    CONSTRAINT chk_payment_refunds_positive CHECK (amount > 0)
);

CREATE INDEX idx_payments_user_id ON payments(user_id);
CREATE INDEX idx_payments_status ON payments(status);
CREATE INDEX idx_payment_refunds_payment_id ON payment_refunds(payment_id);
