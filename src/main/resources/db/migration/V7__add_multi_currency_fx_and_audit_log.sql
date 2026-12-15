CREATE TABLE fx_rates (
    id BIGSERIAL PRIMARY KEY,
    base_currency VARCHAR(3) NOT NULL,
    quote_currency VARCHAR(3) NOT NULL,
    rate NUMERIC(19,6) NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_fx_pair UNIQUE (base_currency, quote_currency),
    CONSTRAINT chk_fx_rate_positive CHECK (rate > 0)
);

INSERT INTO fx_rates (base_currency, quote_currency, rate)
VALUES
    ('USD', 'EUR', 0.920000),
    ('EUR', 'USD', 1.086957),
    ('USD', 'GBP', 0.790000),
    ('GBP', 'USD', 1.265823),
    ('USD', 'TRY', 35.000000),
    ('TRY', 'USD', 0.028571);

-- Seed per-currency FX clearing position accounts (system-owned, allow negative)
INSERT INTO ledger_accounts (code, user_id, account_type, currency, allow_negative, balance)
VALUES
    ('FX_POSITION:USD', NULL, 'SYSTEM', 'USD', TRUE, 0.00),
    ('FX_POSITION:EUR', NULL, 'SYSTEM', 'EUR', TRUE, 0.00),
    ('FX_POSITION:GBP', NULL, 'SYSTEM', 'GBP', TRUE, 0.00),
    ('FX_POSITION:TRY', NULL, 'SYSTEM', 'TRY', TRUE, 0.00);

CREATE TABLE audit_logs (
    id BIGSERIAL PRIMARY KEY,
    actor_user_id BIGINT,
    action VARCHAR(80) NOT NULL,
    resource_type VARCHAR(50) NOT NULL,
    resource_id VARCHAR(100) NOT NULL,
    trace_id VARCHAR(64),
    request_id VARCHAR(64),
    metadata TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_audit_logs_actor ON audit_logs(actor_user_id, created_at DESC);
CREATE INDEX idx_audit_logs_resource ON audit_logs(resource_type, resource_id);

-- Reuse append-only trigger function so audit_logs cannot be altered or deleted
CREATE TRIGGER trg_audit_logs_append_only
    BEFORE UPDATE OR DELETE ON audit_logs
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_mutation();
