--liquibase formatted sql

--changeset ivan:003-wallet-held
ALTER TABLE wallets ADD COLUMN held NUMERIC(19, 2) NOT NULL DEFAULT 0;
ALTER TABLE wallets ADD CONSTRAINT wallets_held_within_balance CHECK (held >= 0 AND held <= balance);
--rollback ALTER TABLE wallets DROP COLUMN held;

--changeset ivan:003-holds
CREATE TABLE holds (
    id              UUID           PRIMARY KEY,
    wallet_id       UUID           NOT NULL REFERENCES wallets (id),
    amount          NUMERIC(19, 2) NOT NULL,
    captured_amount NUMERIC(19, 2),
    status          VARCHAR(16)    NOT NULL,
    idempotency_key VARCHAR(64)    NOT NULL,
    expires_at      TIMESTAMPTZ    NOT NULL,
    created_at      TIMESTAMPTZ    NOT NULL,
    updated_at      TIMESTAMPTZ    NOT NULL,
    CONSTRAINT holds_idempotency_key_unique UNIQUE (idempotency_key),
    CONSTRAINT holds_amount_positive CHECK (amount > 0),
    CONSTRAINT holds_status_known CHECK (status IN ('ACTIVE', 'CAPTURED', 'VOIDED', 'EXPIRED')),
    CONSTRAINT holds_captured_amount_valid CHECK (
        (status = 'CAPTURED' AND captured_amount > 0 AND captured_amount <= amount)
        OR (status <> 'CAPTURED' AND captured_amount IS NULL))
);
CREATE INDEX holds_active_expiry_idx ON holds (expires_at) WHERE status = 'ACTIVE';
--rollback DROP TABLE holds;

--changeset ivan:003-operation-capture
ALTER TABLE operations DROP CONSTRAINT operations_type_known;
ALTER TABLE operations ADD CONSTRAINT operations_type_known
    CHECK (type IN ('DEPOSIT', 'WITHDRAW', 'TRANSFER_IN', 'TRANSFER_OUT', 'CAPTURE'));
ALTER TABLE operations ADD COLUMN hold_id UUID REFERENCES holds (id);
--rollback ALTER TABLE operations DROP COLUMN hold_id;
