package io.github.ivanbely.wallet.ledger;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

/** Append-only: the schema rejects UPDATE, DELETE and TRUNCATE on ledger tables. */
@Repository
public class LedgerRepository {

    private final JdbcClient jdbc;

    public LedgerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Writes the entry and all its postings in one statement, so the ledger costs one round trip. */
    public void insert(LedgerEntry entry) {
        List<Posting> postings = entry.postings();
        StringBuilder sql = new StringBuilder("""
                WITH entry AS (
                    INSERT INTO ledger_entries (id, type, operation_id, transfer_id, hold_id, created_at)
                    VALUES (:id, :type, :operationId, :transferId, :holdId, :createdAt)
                )
                INSERT INTO ledger_postings (entry_id, line, wallet_id, account, amount) VALUES
                """);
        for (int i = 0; i < postings.size(); i++) {
            sql.append(i == 0 ? "" : ", ")
                    .append("(:id, %1$d, :wallet%1$d, :account%1$d, :amount%1$d)".formatted(i + 1));
        }
        JdbcClient.StatementSpec statement = jdbc.sql(sql.toString())
                .param("id", entry.id())
                .param("type", entry.type().name())
                .param("operationId", entry.operationId())
                .param("transferId", entry.transferId())
                .param("holdId", entry.holdId())
                .param("createdAt", entry.createdAt());
        for (int i = 0; i < postings.size(); i++) {
            Posting posting = postings.get(i);
            statement = statement
                    .param("wallet" + (i + 1), posting.walletId())
                    .param("account" + (i + 1), posting.account().name())
                    .param("amount" + (i + 1), posting.amount());
        }
        statement.update();
    }
}
