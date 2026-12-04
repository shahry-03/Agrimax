-- Optimistic locking + idempotency + 6-state escrow + Voice PIN
ALTER TABLE fintech.wallets
    ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE fintech.transactions
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(128);

CREATE UNIQUE INDEX IF NOT EXISTS uq_transactions_idempotency
    ON fintech.transactions(idempotency_key)
    WHERE idempotency_key IS NOT NULL;

ALTER TABLE fintech.escrow
    ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS delivery_otp_hash VARCHAR(128),
    ADD COLUMN IF NOT EXISTS dispute_reason TEXT,
    ADD COLUMN IF NOT EXISTS disputed_by UUID,
    ADD COLUMN IF NOT EXISTS expires_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS idx_escrow_status_expires
    ON fintech.escrow(status, expires_at)
    WHERE expires_at IS NOT NULL;

ALTER TABLE identity.users
    ADD COLUMN IF NOT EXISTS voice_pin_hash VARCHAR(128);