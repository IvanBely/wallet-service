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
 * Balance changes are single conditional UPDATE statements. The row lock is held only for the
 * duration of that statement inside the surrounding transaction, and the read and the write
 * cannot interleave with another request, so concurrent requests never lose an update.
 */
@Repository
public class WalletRepository {

    private final JdbcClient jdbc;

    public WalletRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Wallet insert(UUID id) {
        return jdbc.sql("""
                        INSERT INTO wallets (id) VALUES (:id)
                        RETURNING id, balance, held, created_at, updated_at
                        """)
                .param("id", id)
                .query(Wallet.class)
                .single();
    }

    public Optional<Wallet> findById(UUID id) {
        return jdbc.sql("SELECT id, balance, held, created_at, updated_at FROM wallets WHERE id = :id")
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
        return jdbc.sql("SELECT id FROM wallets WHERE id IN (:first, :second) ORDER BY id FOR UPDATE")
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
        jdbc.sql("SELECT id FROM wallets WHERE id IN (:ids) ORDER BY id FOR UPDATE")
                .param("ids", ids)
                .query(UUID.class)
                .list();
    }
}
