--liquibase formatted sql

--changeset ivan:005-ledger-tables
-- Double-entry ledger. An account is (wallet, kind) for wallet money or (NULL, kind) for the outside world:
-- AVAILABLE and HELD belong to a wallet, EXTERNAL is where deposits come from and withdrawals go,
-- SETTLEMENT is where captured holds go. There is deliberately no accounts table: postings would reference
-- its EXTERNAL row from every deposit, and the KEY SHARE locks of those foreign-key checks would make that
-- one row a hot spot.
--
-- The service writes an entry before it locks the wallet row, to keep the lock short. So the foreign keys to
-- the operation, transfer, hold and wallet are checked at commit (deferred): the operation does not exist yet
-- when its entry is written, and a missing wallet is reported by the balance update rather than by the ledger.
CREATE TABLE ledger_entries (
    id           UUID        PRIMARY KEY,
    type         VARCHAR(16) NOT NULL,
    operation_id UUID        REFERENCES operations (id) DEFERRABLE INITIALLY DEFERRED,
    transfer_id  UUID        REFERENCES transfers (id) DEFERRABLE INITIALLY DEFERRED,
    hold_id      UUID        REFERENCES holds (id) DEFERRABLE INITIALLY DEFERRED,
    created_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT ledger_entries_type_known CHECK (type IN (
        'OPENING', 'DEPOSIT', 'WITHDRAW', 'TRANSFER', 'AUTHORIZE', 'CAPTURE', 'VOID', 'EXPIRE'))
);

CREATE TABLE ledger_postings (
    entry_id  UUID           NOT NULL REFERENCES ledger_entries (id),
    line      SMALLINT       NOT NULL,
    wallet_id UUID           REFERENCES wallets (id) DEFERRABLE INITIALLY DEFERRED,
    account   VARCHAR(16)    NOT NULL,
    amount    NUMERIC(19, 2) NOT NULL,
    PRIMARY KEY (entry_id, line),
    CONSTRAINT ledger_postings_account_known CHECK (account IN ('AVAILABLE', 'HELD', 'EXTERNAL', 'SETTLEMENT')),
    CONSTRAINT ledger_postings_wallet_account CHECK ((account IN ('AVAILABLE', 'HELD')) = (wallet_id IS NOT NULL)),
    CONSTRAINT ledger_postings_amount_non_zero CHECK (amount <> 0)
);
CREATE INDEX ledger_postings_wallet_idx ON ledger_postings (wallet_id) WHERE wallet_id IS NOT NULL;
--rollback DROP TABLE ledger_postings;
--rollback DROP TABLE ledger_entries;

--changeset ivan:005-ledger-balanced-function splitStatements:false
-- Every entry must have at least two postings that sum to zero. Checked at the end of the statement that
-- inserts them: the service writes an entry with all its postings in one statement, before it takes the wallet
-- lock, so the check costs nothing under the lock. A writer that needs several statements for one entry can
-- postpone the check to commit with SET CONSTRAINTS ledger_entries_balanced, ledger_postings_balanced DEFERRED.
CREATE FUNCTION ledger_entry_must_balance() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    checked_entry UUID;
    total         NUMERIC;
    lines         INTEGER;
BEGIN
    -- separate statements: PL/pgSQL plans each one on first use, and NEW has only one of these columns
    IF TG_TABLE_NAME = 'ledger_entries' THEN
        checked_entry := NEW.id;
    ELSE
        checked_entry := NEW.entry_id;
    END IF;
    SELECT COALESCE(sum(amount), 0), count(*) INTO total, lines
    FROM ledger_postings WHERE entry_id = checked_entry;
    IF total <> 0 OR lines < 2 THEN
        RAISE EXCEPTION 'ledger entry % is not balanced: % postings sum to %', checked_entry, lines, total
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$;
--rollback DROP FUNCTION ledger_entry_must_balance();

--changeset ivan:005-ledger-balanced-triggers
CREATE CONSTRAINT TRIGGER ledger_entries_balanced
    AFTER INSERT ON ledger_entries DEFERRABLE INITIALLY IMMEDIATE
    FOR EACH ROW EXECUTE FUNCTION ledger_entry_must_balance();
CREATE CONSTRAINT TRIGGER ledger_postings_balanced
    AFTER INSERT ON ledger_postings DEFERRABLE INITIALLY IMMEDIATE
    FOR EACH ROW EXECUTE FUNCTION ledger_entry_must_balance();
--rollback DROP TRIGGER ledger_postings_balanced ON ledger_postings;
--rollback DROP TRIGGER ledger_entries_balanced ON ledger_entries;

--changeset ivan:005-ledger-append-only-function splitStatements:false
CREATE FUNCTION ledger_is_append_only() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only: % is not allowed; post a correcting entry instead', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$;
--rollback DROP FUNCTION ledger_is_append_only();

--changeset ivan:005-ledger-append-only-triggers
CREATE TRIGGER ledger_entries_append_only
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_is_append_only();
CREATE TRIGGER ledger_entries_no_truncate
    BEFORE TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_is_append_only();
CREATE TRIGGER ledger_postings_append_only
    BEFORE UPDATE OR DELETE ON ledger_postings
    FOR EACH ROW EXECUTE FUNCTION ledger_is_append_only();
CREATE TRIGGER ledger_postings_no_truncate
    BEFORE TRUNCATE ON ledger_postings
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_is_append_only();
--rollback DROP TRIGGER ledger_postings_no_truncate ON ledger_postings;
--rollback DROP TRIGGER ledger_postings_append_only ON ledger_postings;
--rollback DROP TRIGGER ledger_entries_no_truncate ON ledger_entries;
--rollback DROP TRIGGER ledger_entries_append_only ON ledger_entries;

--changeset ivan:005-ledger-opening-balances
-- Wallets created before the ledger existed get one opening entry each, so reconciliation holds from day one.
CREATE TEMPORARY TABLE opening ON COMMIT DROP AS
SELECT w.id AS wallet_id,
       gen_random_uuid() AS entry_id,
       w.balance - w.held + COALESCE((SELECT sum(s.amount) FROM wallet_credit_shards s WHERE s.wallet_id = w.id), 0)
           AS available,
       w.held
FROM wallets w;
DELETE FROM opening WHERE available = 0 AND held = 0;
INSERT INTO ledger_entries (id, type, created_at) SELECT entry_id, 'OPENING', now() FROM opening;
INSERT INTO ledger_postings (entry_id, line, wallet_id, account, amount)
SELECT entry_id, 1, wallet_id, 'AVAILABLE', available FROM opening WHERE available <> 0
UNION ALL
SELECT entry_id, 2, wallet_id, 'HELD', held FROM opening WHERE held <> 0
UNION ALL
SELECT entry_id, 3, NULL, 'EXTERNAL', -(available + held) FROM opening;
-- the rows go away with the tables in the rollback of 005-ledger-tables
--rollback empty
