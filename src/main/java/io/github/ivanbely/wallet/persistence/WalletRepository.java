package io.github.ivanbely.wallet.persistence;

import io.github.ivanbely.wallet.domain.Wallet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Balance changes are single conditional UPDATE statements: the check and the write cannot interleave with
 * another request, so concurrent requests never lose an update.
 *
 * <p>Explicit row locks use {@code FOR NO KEY UPDATE}, the lock an UPDATE takes anyway. {@code FOR UPDATE} would
 * also block the {@code KEY SHARE} locks that foreign-key checks take when rows referencing a wallet are
 * inserted (operations, holds, shards), and that leads to deadlocks with sharded deposits.
 *
 * <p>Lock order across the service: hold row, then wallet rows in id order, then the wallet's credit shards in
 * shard order.
 *
 * <p>The daily limit counter ({@code debited_today} of {@code debited_day}) is checked and moved by the same
 * statements that move the money, so it is exactly as safe under concurrency as the balance itself.
 */
@Repository
public class WalletRepository {

    private final JdbcClient jdbc;

    public WalletRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Debited today: the counter belongs to {@code debited_day}, on any other day nothing was debited yet. */
    private static final String DEBITED_TODAY = "(CASE WHEN debited_day = :today THEN debited_today ELSE 0 END)";

    public void insert(UUID id, int creditShards, BigDecimal dailyLimit) {
        jdbc.sql("INSERT INTO wallets (id, credit_shards, daily_debit_limit) VALUES (:id, :shards, :limit)")
                .param("id", id)
                .param("shards", creditShards)
                .param("limit", dailyLimit)
                .update();
        if (creditShards > 0) {
            jdbc.sql("""
                            INSERT INTO wallet_credit_shards (wallet_id, shard)
                            SELECT :id, s FROM generate_series(0, :shards - 1) AS s
                            """)
                    .param("id", id)
                    .param("shards", creditShards)
                    .update();
        }
    }

    public Optional<Wallet> findById(UUID id, LocalDate today) {
        return jdbc.sql("""
                        SELECT w.id,
                               w.balance + COALESCE((SELECT sum(s.amount) FROM wallet_credit_shards s
                                                     WHERE s.wallet_id = w.id), 0) AS balance,
                               w.held, w.credit_shards, w.daily_debit_limit AS daily_limit,
                               CASE WHEN w.debited_day = :today THEN w.debited_today ELSE 0 END AS debited_today,
                               w.created_at, w.updated_at
                        FROM wallets w
                        WHERE w.id = :id
                        """)
                .param("id", id)
                .param("today", today)
                .query(Wallet.class)
                .optional();
    }

    /** Sets or (with null) removes the daily limit; false if there is no such wallet. */
    public boolean setDailyLimit(UUID id, BigDecimal dailyLimit) {
        return jdbc.sql("UPDATE wallets SET daily_debit_limit = :limit, updated_at = now() WHERE id = :id")
                .param("id", id)
                .param("limit", dailyLimit)
                .update() == 1;
    }

    /** Why a debit or reservation of {@code amount} was refused, read after the fact; empty if no such wallet. */
    public Optional<DebitState> debitState(UUID id, LocalDate today) {
        return jdbc.sql("SELECT balance - held AS available, daily_debit_limit AS daily_limit, "
                        + DEBITED_TODAY + " AS debited_today FROM wallets WHERE id = :id")
                .param("id", id)
                .param("today", today)
                .query(DebitState.class)
                .optional();
    }

    public record DebitState(BigDecimal available, BigDecimal dailyLimit, BigDecimal debitedToday) {

        public boolean limitAllows(BigDecimal amount) {
            return dailyLimit == null || debitedToday.add(amount).compareTo(dailyLimit) <= 0;
        }
    }

    public boolean exists(UUID id) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM wallets WHERE id = :id)")
                .param("id", id)
                .query(Boolean.class)
                .single();
    }

    /** Credits a wallet that is not sharded; empty if it does not exist or is sharded. */
    public Optional<BigDecimal> creditUnsharded(UUID id, BigDecimal amount) {
        return jdbc.sql("""
                        UPDATE wallets SET balance = balance + :amount, updated_at = now()
                        WHERE id = :id AND credit_shards = 0
                        RETURNING balance
                        """)
                .param("id", id)
                .param("amount", amount)
                .query(BigDecimal.class)
                .optional();
    }

    /** Number of credit shards, or empty if the wallet does not exist. Reads without locking. */
    public Optional<Integer> creditShards(UUID id) {
        return jdbc.sql("SELECT credit_shards FROM wallets WHERE id = :id")
                .param("id", id)
                .query(Integer.class)
                .optional();
    }

    /** Adds to one shard only: the wallet row is not locked, so concurrent deposits do not queue on it. */
    public void creditShard(UUID id, int shard, BigDecimal amount) {
        jdbc.sql("UPDATE wallet_credit_shards SET amount = amount + :amount WHERE wallet_id = :id AND shard = :shard")
                .param("id", id)
                .param("shard", shard)
                .param("amount", amount)
                .update();
    }

    /**
     * Moves everything parked in the wallet's shards into its balance. Locks the wallet row first, then the shards
     * in shard order (see the class comment for the global lock order).
     *
     * @return the amount moved; zero for a wallet without shards
     */
    public BigDecimal foldCreditShards(UUID id) {
        jdbc.sql("SELECT id FROM wallets WHERE id = :id FOR NO KEY UPDATE").param("id", id).query(UUID.class).list();
        BigDecimal parked = jdbc.sql("""
                        SELECT amount FROM wallet_credit_shards WHERE wallet_id = :id ORDER BY shard FOR UPDATE
                        """)
                .param("id", id)
                .query(BigDecimal.class)
                .list()
                .stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (parked.signum() > 0) {
            jdbc.sql("UPDATE wallet_credit_shards SET amount = 0 WHERE wallet_id = :id AND amount > 0")
                    .param("id", id)
                    .update();
            jdbc.sql("UPDATE wallets SET balance = balance + :parked, updated_at = now() WHERE id = :id")
                    .param("id", id)
                    .param("parked", parked)
                    .update();
        }
        return parked;
    }

    /** Returns the new balance, or empty if the wallet does not exist. */
    public Optional<BigDecimal> credit(UUID id, BigDecimal amount) {
        return jdbc.sql("""
                        UPDATE wallets SET balance = balance + :amount, updated_at = now()
                        WHERE id = :id
                        RETURNING balance
                        """)
                .param("id", id)
                .param("amount", amount)
                .query(BigDecimal.class)
                .optional();
    }

    /**
     * Returns the new balance, or empty if the wallet does not exist, its available amount (balance minus held)
     * is less than {@code amount}, or {@code amount} does not fit into today's limit.
     */
    public Optional<BigDecimal> debitIfSufficient(UUID id, BigDecimal amount, LocalDate today) {
        return jdbc.sql("""
                        UPDATE wallets SET balance = balance - :amount, updated_at = now(),
                                           debited_today = %1$s + :amount, debited_day = :today
                        WHERE id = :id AND balance - held >= :amount
                          AND (daily_debit_limit IS NULL OR %1$s + :amount <= daily_debit_limit)
                        RETURNING balance
                        """.formatted(DEBITED_TODAY))
                .param("id", id)
                .param("amount", amount)
                .param("today", today)
                .query(BigDecimal.class)
                .optional();
    }

    /**
     * Locks both wallets of a transfer. Rows are always locked in ascending id order, so two opposite
     * transfers (A to B and B to A) wait for each other instead of deadlocking.
     */
    public List<UUID> lockInIdOrder(UUID first, UUID second) {
        return jdbc.sql("SELECT id FROM wallets WHERE id IN (:first, :second) ORDER BY id FOR NO KEY UPDATE")
                .param("first", first)
                .param("second", second)
                .query(UUID.class)
                .list();
    }

    /**
     * Reserves {@code amount} if available and within today's limit (a hold counts against the limit like a
     * debit); returns false if the wallet is missing, lacks available funds or the limit does not allow it.
     */
    public boolean reserveIfAvailable(UUID id, BigDecimal amount, LocalDate today) {
        return jdbc.sql("""
                        UPDATE wallets SET held = held + :amount, updated_at = now(),
                                           debited_today = %1$s + :amount, debited_day = :today
                        WHERE id = :id AND balance - held >= :amount
                          AND (daily_debit_limit IS NULL OR %1$s + :amount <= daily_debit_limit)
                        """.formatted(DEBITED_TODAY))
                .param("id", id)
                .param("amount", amount)
                .param("today", today)
                .update() == 1;
    }

    /**
     * Takes {@code captured} out of the balance and releases the whole {@code reserved} amount. The part that is
     * not captured goes back to the daily limit of {@code holdDay}, the day the hold was counted against.
     */
    public BigDecimal captureReserved(UUID id, BigDecimal reserved, BigDecimal captured, LocalDate holdDay) {
        return jdbc.sql("""
                        UPDATE wallets SET balance = balance - :captured, held = held - :reserved, updated_at = now(),
                                           %s
                        WHERE id = :id
                        RETURNING balance
                        """.formatted(RETURN_TO_LIMIT))
                .param("id", id)
                .param("reserved", reserved)
                .param("captured", captured)
                .param("returned", reserved.subtract(captured))
                .param("holdDay", holdDay)
                .query(BigDecimal.class)
                .single();
    }

    /** Releases a reservation; the amount goes back to the daily limit of {@code holdDay} (see captureReserved). */
    public void release(UUID id, BigDecimal amount, LocalDate holdDay) {
        jdbc.sql("UPDATE wallets SET held = held - :amount, updated_at = now(), " + RETURN_TO_LIMIT + " WHERE id = :id")
                .param("id", id)
                .param("amount", amount)
                .param("returned", amount)
                .param("holdDay", holdDay)
                .update();
    }

    /**
     * Gives a hold's unspent amount back to the limit, but only if the counter still belongs to the hold's day: a
     * hold from yesterday voided today must not raise today's allowance. Never below zero: holds made before the
     * limit existed were not counted.
     */
    private static final String RETURN_TO_LIMIT = """
            debited_today = CASE WHEN debited_day = :holdDay THEN GREATEST(debited_today - :returned, 0)
                                 ELSE debited_today END""";

    /**
     * Locks wallets in PostgreSQL's uuid order, the same order {@link #lockInIdOrder} uses. Sorting in Java would
     * not do: {@code UUID.compareTo} compares signed longs and disagrees with PostgreSQL for some ids, which
     * would reintroduce deadlocks with transfers.
     */
    public void lockAllInIdOrder(Collection<UUID> ids) {
        jdbc.sql("SELECT id FROM wallets WHERE id IN (:ids) ORDER BY id FOR NO KEY UPDATE")
                .param("ids", ids)
                .query(UUID.class)
                .list();
    }
}
