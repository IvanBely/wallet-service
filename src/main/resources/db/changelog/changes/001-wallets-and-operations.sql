--liquibase formatted sql

--changeset ivan:001-wallets
CREATE TABLE wallets (
    id         UUID           PRIMARY KEY,
    balance    NUMERIC(19, 2) NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT wallets_balance_non_negative CHECK (balance >= 0)
);
--rollback DROP TABLE wallets;

--changeset ivan:001-operations
CREATE TABLE operations (
    id            UUID           PRIMARY KEY,
    wallet_id     UUID           NOT NULL REFERENCES wallets (id),
    type          VARCHAR(16)    NOT NULL,
    amount        NUMERIC(19, 2) NOT NULL,
    balance_after NUMERIC(19, 2) NOT NULL,
    created_at    TIMESTAMPTZ    NOT NULL,
    CONSTRAINT operations_amount_positive CHECK (amount > 0),
    CONSTRAINT operations_type_known CHECK (type IN ('DEPOSIT', 'WITHDRAW'))
);
CREATE INDEX operations_wallet_history_idx ON operations (wallet_id, created_at DESC, id DESC);
--rollback DROP TABLE operations;
