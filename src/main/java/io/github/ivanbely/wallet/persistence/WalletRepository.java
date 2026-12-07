package io.github.ivanbely.wallet.persistence;

import io.github.ivanbely.wallet.domain.Wallet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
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
 */
@Repository
public class WalletRepository {

    private final JdbcClient jdbc;

    public WalletRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, int creditShards) {
        jdbc.sql("INSERT INTO wallets (id, credit_shards) VALUES (:id, :shards)")
                .param("id", id)
                .param("shards", creditShards)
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

    public Optional<Wallet> findById(UUID id) {
        return jdbc.sql("""
                        SELECT w.id,
                               w.balance + COALESCE((SELECT sum(s.amount) FROM wallet_credit_shards s
                                                     WHERE s.wallet_id = w.id), 0) AS balance,
                               w.held, w.credit_shards, w.created_at, w.updated_at
                        FROM wallets w
                        WHERE w.id = :id
                        """)
                .param("id", id)
                .query(Wallet.class)
                .optional();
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
     * Returns the new balance, or empty if the wallet does not exist or its available amount (balance minus
     * held) is less than {@code amount}.
     */
    public Optional<BigDecimal> debitIfSufficient(UUID id, BigDecimal amount) {
        return jdbc.sql("""
                        UPDATE wallets SET balance = balance - :amount, updated_at = now()
                        WHERE id = :id AND balance - held >= :amount
                        RETURNING balance
                        """)
                .param("id", id)
                .param("amount", amount)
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

    /** Reserves {@code amount} if available; returns false if the wallet is missing or lacks available funds. */
    public boolean reserveIfAvailable(UUID id, BigDecimal amount) {
        return jdbc.sql("""
                        UPDATE wallets SET held = held + :amount, updated_at = now()
                        WHERE id = :id AND balance - held >= :amount
                        """)
                .param("id", id)
                .param("amount", amount)
                .update() == 1;
    }

    /** Takes {@code captured} out of the balance and releases the whole {@code reserved} amount. */
    public BigDecimal captureReserved(UUID id, BigDecimal reserved, BigDecimal captured) {
        return jdbc.sql("""
                        UPDATE wallets SET balance = balance - :captured, held = held - :reserved, updated_at = now()
                        WHERE id = :id
                        RETURNING balance
                        """)
                .param("id", id)
                .param("reserved", reserved)
                .param("captured", captured)
                .query(BigDecimal.class)
                .single();
    }

    public void release(UUID id, BigDecimal amount) {
        jdbc.sql("UPDATE wallets SET held = held - :amount, updated_at = now() WHERE id = :id")
                .param("id", id)
                .param("amount", amount)
                .update();
    }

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
