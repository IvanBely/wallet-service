package io.github.ivanbely.wallet.persistence;

import io.github.ivanbely.wallet.domain.Operation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class OperationRepository {

    private final JdbcClient jdbc;

    public OperationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Operation operation) {
        jdbc.sql("""
                        INSERT INTO operations (id, wallet_id, type, amount, balance_after, created_at)
                        VALUES (:id, :walletId, :type, :amount, :balanceAfter, :createdAt)
                        """)
                .param("id", operation.id())
                .param("walletId", operation.walletId())
                .param("type", operation.type().name())
                .param("amount", operation.amount())
                .param("balanceAfter", operation.balanceAfter())
                .param("createdAt", operation.createdAt())
                .update();
    }

    public long countByWallet(UUID walletId) {
        return jdbc.sql("SELECT count(*) FROM operations WHERE wallet_id = :walletId")
                .param("walletId", walletId)
                .query(Long.class)
                .single();
    }
}
