
CREATE TABLE IF NOT EXISTS payments (
    id BIGSERIAL PRIMARY KEY,
    user_id VARCHAR(100) NOT NULL,
    amount NUMERIC(10, 2) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT NOW()
    );

CREATE TABLE IF NOT EXISTS naive_idempotency_keys (
    key VARCHAR(255) NOT NULL      -- no PRIMARY KEY, no UNIQUE: duplicates allowed
    );

CREATE TABLE IF NOT EXISTS idempotency_keys (
    key VARCHAR(255) PRIMARY KEY,
    response_body TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT NOW()
    );






