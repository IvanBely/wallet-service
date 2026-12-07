--liquibase formatted sql

--changeset ivan:002-operation-types
ALTER TABLE operations DROP CONSTRAINT operations_type_known;
ALTER TABLE operations ADD CONSTRAINT operations_type_known
    CHECK (type IN ('DEPOSIT', 'WITHDRAW', 'TRANSFER_IN', 'TRANSFER_OUT'));
--rollback ALTER TABLE operations DROP CONSTRAINT operations_type_known;
--rollback ALTER TABLE operations ADD CONSTRAINT operations_type_known CHECK (type IN ('DEPOSIT', 'WITHDRAW'));

--changeset ivan:002-operation-idempotency
ALTER TABLE operations ADD COLUMN idempotency_key VARCHAR(64);
ALTER TABLE operations ADD CONSTRAINT operations_idempotency_key_unique UNIQUE (idempotency_key);
--rollback ALTER TABLE operations DROP COLUMN idempotency_key;

--changeset ivan:002-transfers
CREATE TABLE transfers (
    id              UUID           PRIMARY KEY,
    from_wallet_id  UUID           NOT NULL REFERENCES wallets (id),
    to_wallet_id    UUID           NOT NULL REFERENCES wallets (id),
    amount          NUMERIC(19, 2) NOT NULL,
    idempotency_key VARCHAR(64)    NOT NULL,
    created_at      TIMESTAMPTZ    NOT NULL,
    CONSTRAINT transfers_idempotency_key_unique UNIQUE (idempotency_key),
    CONSTRAINT transfers_amount_positive CHECK (amount > 0),
    CONSTRAINT transfers_distinct_wallets CHECK (from_wallet_id <> to_wallet_id)
);
ALTER TABLE operations ADD COLUMN transfer_id UUID REFERENCES transfers (id);
--rollback ALTER TABLE operations DROP COLUMN transfer_id;
--rollback DROP TABLE transfers;
