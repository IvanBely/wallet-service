package io.github.ivanbely.wallet.persistence;

import io.github.ivanbely.wallet.domain.Wallet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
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
                        RETURNING id, balance, created_at, updated_at
                        """)
                .param("id", id)
                .query(Wallet.class)
                .single();
    }

    public Optional<Wallet> findById(UUID id) {
        return jdbc.sql("SELECT id, balance, created_at, updated_at FROM wallets WHERE id = :id")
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

    /** Returns the new balance, or empty if the wallet does not exist or has less than {@code amount}. */
    public Optional<BigDecimal> debitIfSufficient(UUID id, BigDecimal amount) {
        return jdbc.sql("""
                        UPDATE wallets SET balance = balance - :amount, updated_at = now()
                        WHERE id = :id AND balance >= :amount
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
}
