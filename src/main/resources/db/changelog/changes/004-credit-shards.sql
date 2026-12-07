--liquibase formatted sql

--changeset ivan:004-credit-shards
ALTER TABLE wallets ADD COLUMN credit_shards SMALLINT NOT NULL DEFAULT 0;
ALTER TABLE wallets ADD CONSTRAINT wallets_credit_shards_range CHECK (credit_shards BETWEEN 0 AND 64);
CREATE TABLE wallet_credit_shards (
    wallet_id UUID           NOT NULL REFERENCES wallets (id),
    shard     SMALLINT       NOT NULL,
    amount    NUMERIC(19, 2) NOT NULL DEFAULT 0,
    PRIMARY KEY (wallet_id, shard),
    CONSTRAINT wallet_credit_shards_non_negative CHECK (amount >= 0)
);
--rollback DROP TABLE wallet_credit_shards;
--rollback ALTER TABLE wallets DROP COLUMN credit_shards;

--changeset ivan:004-balance-after-optional
-- deposits into a sharded wallet do not lock the wallet row, so there is no exact balance to record
ALTER TABLE operations ALTER COLUMN balance_after DROP NOT NULL;
--rollback ALTER TABLE operations ALTER COLUMN balance_after SET NOT NULL;
