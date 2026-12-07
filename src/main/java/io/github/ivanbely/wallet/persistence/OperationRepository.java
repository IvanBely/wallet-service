package io.github.ivanbely.wallet.persistence;

import io.github.ivanbely.wallet.domain.Operation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class OperationRepository {

    private static final String COLUMNS = "id, wallet_id, type, amount, balance_after, transfer_id, hold_id, created_at";

    private final JdbcClient jdbc;

    public OperationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts the operation unless another one already holds the same idempotency key.
     *
     * @throws DuplicateKeyInsertException if the key is taken
     */
    public void insert(Operation operation, String idempotencyKey) {
        int inserted = jdbc.sql("""
                        INSERT INTO operations (id, wallet_id, type, amount, balance_after, transfer_id, hold_id,
                                                created_at, idempotency_key)
                        VALUES (:id, :walletId, :type, :amount, :balanceAfter, :transferId, :holdId,
                                :createdAt, :key)
                        ON CONFLICT (idempotency_key) DO NOTHING
                        """)
                .param("id", operation.id())
                .param("walletId", operation.walletId())
                .param("type", operation.type().name())
                .param("amount", operation.amount())
                .param("balanceAfter", operation.balanceAfter())
                .param("transferId", operation.transferId())
                .param("holdId", operation.holdId())
                .param("createdAt", operation.createdAt())
                .param("key", idempotencyKey)
                .update();
        if (inserted == 0) {
            throw new DuplicateKeyInsertException();
        }
    }

    public Optional<Operation> findByIdempotencyKey(String key) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM operations WHERE idempotency_key = :key")
                .param("key", key)
                .query(Operation.class)
                .optional();
    }

    /** Newest first; keyset pagination on (created_at, id) so deep pages cost the same as the first one. */
    public List<Operation> findPage(UUID walletId, OffsetDateTime beforeCreatedAt, UUID beforeId, int limit) {
        String after = beforeCreatedAt == null ? "" : " AND (created_at, id) < (:createdAt, :id)";
        return jdbc.sql("SELECT " + COLUMNS + " FROM operations WHERE wallet_id = :walletId" + after
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit")
                .param("walletId", walletId)
                .param("createdAt", beforeCreatedAt)
                .param("id", beforeId)
                .param("limit", limit)
                .query(Operation.class)
                .list();
    }

    public long countByWallet(UUID walletId) {
        return jdbc.sql("SELECT count(*) FROM operations WHERE wallet_id = :walletId")
                .param("walletId", walletId)
                .query(Long.class)
                .single();
    }
}
