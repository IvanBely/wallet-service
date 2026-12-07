package io.github.ivanbely.wallet.persistence;

import io.github.ivanbely.wallet.domain.Transfer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class TransferRepository {

    private final JdbcClient jdbc;

    public TransferRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @throws DuplicateKeyInsertException if a transfer with this idempotency key already exists */
    public void insert(Transfer transfer, String idempotencyKey) {
        int inserted = jdbc.sql("""
                        INSERT INTO transfers (id, from_wallet_id, to_wallet_id, amount, idempotency_key, created_at)
                        VALUES (:id, :from, :to, :amount, :key, :createdAt)
                        ON CONFLICT (idempotency_key) DO NOTHING
                        """)
                .param("id", transfer.id())
                .param("from", transfer.fromWalletId())
                .param("to", transfer.toWalletId())
                .param("amount", transfer.amount())
                .param("key", idempotencyKey)
                .param("createdAt", transfer.createdAt())
                .update();
        if (inserted == 0) {
            throw new DuplicateKeyInsertException();
        }
    }

    public Optional<Transfer> findByIdempotencyKey(String key) {
        return jdbc.sql("""
                        SELECT id, from_wallet_id, to_wallet_id, amount, created_at
                        FROM transfers WHERE idempotency_key = :key
                        """)
                .param("key", key)
                .query(Transfer.class)
                .optional();
    }
}
