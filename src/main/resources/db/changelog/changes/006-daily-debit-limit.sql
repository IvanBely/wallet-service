--liquibase formatted sql

--changeset ivan:006-daily-debit-limit
-- Optional limit on what a wallet can send out in one calendar day: withdrawals, outgoing transfers and holds.
-- The counter lives on the wallet row so that the check and the increment are part of the same conditional
-- UPDATE that moves the money: no extra statement, no extra lock, and concurrent requests cannot overshoot.
-- debited_today belongs to debited_day; on another day it counts as zero and is reset by the next debit.
ALTER TABLE wallets ADD COLUMN daily_debit_limit NUMERIC(19, 2);
ALTER TABLE wallets ADD COLUMN debited_today NUMERIC(19, 2) NOT NULL DEFAULT 0;
ALTER TABLE wallets ADD COLUMN debited_day DATE;
ALTER TABLE wallets ADD CONSTRAINT wallets_daily_debit_limit_positive CHECK (daily_debit_limit > 0);
ALTER TABLE wallets ADD CONSTRAINT wallets_debited_today_non_negative CHECK (debited_today >= 0);
--rollback ALTER TABLE wallets DROP COLUMN debited_day;
--rollback ALTER TABLE wallets DROP COLUMN debited_today;
--rollback ALTER TABLE wallets DROP COLUMN daily_debit_limit;
