package io.github.ivanbely.wallet.persistence;

import io.github.ivanbely.wallet.domain.Hold;
import io.github.ivanbely.wallet.domain.HoldStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class HoldRepository {

    private static final String COLUMNS =
            "id, wallet_id, amount, captured_amount, status, expires_at, created_at, updated_at";

    private final JdbcClient jdbc;

    public HoldRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @throws DuplicateKeyInsertException if a hold with this idempotency key already exists */
    public void insert(Hold hold, String idempotencyKey) {
        int inserted = jdbc.sql("""
                        INSERT INTO holds (id, wallet_id, amount, status, idempotency_key, expires_at, created_at,
                                           updated_at)
                        VALUES (:id, :walletId, :amount, 'ACTIVE', :key, :expiresAt, :createdAt, :createdAt)
                        ON CONFLICT (idempotency_key) DO NOTHING
                        """)
                .param("id", hold.id())
                .param("walletId", hold.walletId())
                .param("amount", hold.amount())
                .param("key", idempotencyKey)
                .param("expiresAt", hold.expiresAt())
                .param("createdAt", hold.createdAt())
                .update();
        if (inserted == 0) {
            throw new DuplicateKeyInsertException();
        }
    }

    public Optional<Hold> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds WHERE id = :id")
                .param("id", id)
                .query(Hold.class)
                .optional();
    }

    public Optional<Hold> findByIdempotencyKey(String key) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM holds WHERE idempotency_key = :key")
                .param("key", key)
                .query(Hold.class)
                .optional();
    }

    /**
     * Moves an ACTIVE hold to a final state. The {@code status = 'ACTIVE'} condition makes the transition
     * atomic: of two concurrent capture/void/expire attempts exactly one updates the row.
     *
     * @return the updated hold, or empty if it was not ACTIVE (or does not exist)
     */
    public Optional<Hold> finish(UUID id, HoldStatus status, BigDecimal capturedAmount, OffsetDateTime now) {
        return jdbc.sql("""
                        UPDATE holds SET status = :status, captured_amount = :captured, updated_at = :now
                        WHERE id = :id AND status = 'ACTIVE'
                        RETURNING %s
                        """.formatted(COLUMNS))
                .param("id", id)
                .param("status", status.name())
                .param("captured", capturedAmount)
                .param("now", now)
                .query(Hold.class)
                .optional();
    }

    /**
     * Claims up to {@code limit} expired holds. {@code SKIP LOCKED} lets several instances run the expiry job at
     * once: each one takes rows nobody else has locked instead of waiting for them, and a hold that is being
     * captured right now is simply skipped.
     */
    public List<Hold> lockExpired(OffsetDateTime now, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM holds
                        WHERE status = 'ACTIVE' AND expires_at <= :now
                        ORDER BY expires_at
                        LIMIT :limit
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("now", now)
                .param("limit", limit)
                .query(Hold.class)
                .list();
    }

    public void markExpired(List<UUID> ids, OffsetDateTime now) {
        jdbc.sql("UPDATE holds SET status = 'EXPIRED', updated_at = :now WHERE id IN (:ids)")
                .param("ids", ids)
                .param("now", now)
                .update();
    }
}
