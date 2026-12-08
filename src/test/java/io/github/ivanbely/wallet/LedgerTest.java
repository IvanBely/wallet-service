package io.github.ivanbely.wallet;

import io.github.ivanbely.wallet.domain.Hold;
import io.github.ivanbely.wallet.domain.OperationType;
import io.github.ivanbely.wallet.ledger.Reconciliation;
import io.github.ivanbely.wallet.ledger.ReconciliationReport;
import io.github.ivanbely.wallet.service.HoldService;
import io.github.ivanbely.wallet.service.TransferService;
import io.github.ivanbely.wallet.service.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static io.github.ivanbely.wallet.Reconciled.assertReconciled;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/** Double-entry ledger: every balance change is a balanced entry, the ledger is append-only, reconciliation works. */
@SpringBootTest(properties = {"wallet.holds.expiry.enabled=false", "wallet.reconciliation.enabled=false"})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class LedgerTest {

    private static final Duration TTL = Duration.ofMinutes(10);

    @Autowired
    WalletService walletService;

    @Autowired
    TransferService transferService;

    @Autowired
    HoldService holdService;

    @Autowired
    Reconciliation reconciliation;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    MockMvcTester mvc;

    @Test
    void everyBalanceChangeIsABalancedEntry() {
        UUID a = walletService.create().id();
        UUID b = walletService.create(4).id();
        walletService.apply(a, OperationType.DEPOSIT, money("100.00"), key());
        walletService.apply(b, OperationType.DEPOSIT, money("50.00"), key());
        walletService.apply(a, OperationType.WITHDRAW, money("10.00"), key());
        transferService.transfer(a, b, money("20.00"), key());
        Hold captured = holdService.authorize(a, money("30.00"), TTL, key()).value();
        holdService.capture(captured.id(), money("25.00"));
        Hold voided = holdService.authorize(a, money("5.00"), TTL, key()).value();
        holdService.voidHold(voided.id());
        Hold expiring = holdService.authorize(b, money("7.00"), Duration.ofSeconds(1), key()).value();
        holdService.expireDue(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(1), 1_000);

        assertThat(entryTypes(a)).containsExactlyInAnyOrder(
                "DEPOSIT", "WITHDRAW", "TRANSFER", "AUTHORIZE", "CAPTURE", "AUTHORIZE", "VOID");
        assertThat(entryTypes(b)).containsExactlyInAnyOrder("DEPOSIT", "TRANSFER", "AUTHORIZE", "EXPIRE");

        // capture of 25 out of a 30 hold: the hold is emptied, 5 go back, 25 leave to settlement
        assertThat(postingsOfHold(captured.id(), "CAPTURE")).containsExactlyInAnyOrder(
                tuple("HELD", money("-30.00")), tuple("AVAILABLE", money("5.00")), tuple("SETTLEMENT", money("25.00")));
        assertThat(postingsOfHold(expiring.id(), "EXPIRE")).containsExactlyInAnyOrder(
                tuple("HELD", money("-7.00")), tuple("AVAILABLE", money("7.00")));

        assertThat(ledgerBalance(a, "AVAILABLE")).isEqualByComparingTo("45.00");
        assertThat(ledgerBalance(a, "HELD")).isEqualByComparingTo("0.00");
        assertThat(walletService.get(a).available()).isEqualByComparingTo("45.00");
        // b is sharded: its deposit sits in a shard row, and reconciliation must count it
        assertThat(ledgerBalance(b, "AVAILABLE")).isEqualByComparingTo("70.00");
        assertThat(walletService.get(b).available()).isEqualByComparingTo("70.00");

        assertThat(jdbc.sql("SELECT entry_id FROM ledger_postings GROUP BY entry_id HAVING sum(amount) <> 0")
                .query(UUID.class).list()).isEmpty();
        assertReconciled(reconciliation);
    }

    @Test
    void databaseRejectsUnbalancedEntries() {
        UUID walletId = walletService.create().id();

        // one statement, the way the service writes entries: checked at the end of the statement
        assertThatThrownBy(() -> jdbc.sql("""
                        WITH entry AS (INSERT INTO ledger_entries (id, type, created_at)
                                       VALUES (:id, 'DEPOSIT', now()))
                        INSERT INTO ledger_postings (entry_id, line, wallet_id, account, amount)
                        VALUES (:id, 1, :wallet, 'AVAILABLE', 10.00), (:id, 2, NULL, 'EXTERNAL', -9.99)
                        """).param("id", UUID.randomUUID()).param("wallet", walletId).update())
                .rootCause().hasMessageContaining("is not balanced");

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> insertEntry()))
                .rootCause().hasMessageContaining("is not balanced");

        // several statements: the check can be postponed to commit, but not skipped
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            deferBalanceChecks();
            UUID entry = insertEntry();
            insertPosting(entry, 1, walletId, "AVAILABLE", "10.00");
            insertPosting(entry, 2, null, "EXTERNAL", "-9.99");
        })).rootCause().hasMessageContaining("is not balanced");

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            deferBalanceChecks();
            UUID entry = insertEntry();
            insertPosting(entry, 1, walletId, "AVAILABLE", "10.00");
        })).rootCause().hasMessageContaining("is not balanced");

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            deferBalanceChecks();
            UUID entry = insertEntry();
            insertPosting(entry, 1, null, "AVAILABLE", "10.00");
            insertPosting(entry, 2, null, "EXTERNAL", "-10.00");
        })).rootCause().hasMessageContaining("ledger_postings_wallet_account");

        // the wallet foreign key is checked at commit, so a posting for a wallet that does not exist still fails
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            deferBalanceChecks();
            UUID entry = insertEntry();
            insertPosting(entry, 1, UUID.randomUUID(), "AVAILABLE", "10.00");
            insertPosting(entry, 2, null, "EXTERNAL", "-10.00");
        })).rootCause().hasMessageContaining("ledger_postings_wallet_id_fkey");

        // a balanced entry over several statements is fine; system accounts only, so no wallet is affected
        transaction.executeWithoutResult(status -> {
            deferBalanceChecks();
            UUID entry = insertEntry();
            insertPosting(entry, 1, null, "EXTERNAL", "-10.00");
            insertPosting(entry, 2, null, "SETTLEMENT", "10.00");
        });

        assertThat(ledgerBalance(walletId, "AVAILABLE")).isEqualByComparingTo("0.00");
        assertReconciled(reconciliation);
    }

    @Test
    void ledgerIsAppendOnly() {
        UUID walletId = walletService.create().id();
        walletService.apply(walletId, OperationType.DEPOSIT, money("10.00"), key());
        UUID entry = jdbc.sql("SELECT entry_id FROM ledger_postings WHERE wallet_id = :id")
                .param("id", walletId).query(UUID.class).single();

        assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_postings SET amount = amount * 2 WHERE entry_id = :id")
                .param("id", entry).update()).rootCause().hasMessageContaining("append-only: UPDATE");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM ledger_postings WHERE entry_id = :id")
                .param("id", entry).update()).rootCause().hasMessageContaining("append-only: DELETE");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM ledger_entries WHERE id = :id")
                .param("id", entry).update()).rootCause().hasMessageContaining("append-only: DELETE");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE ledger_postings").update())
                .rootCause().hasMessageContaining("append-only: TRUNCATE");

        assertThat(ledgerBalance(walletId, "AVAILABLE")).isEqualByComparingTo("10.00");
    }

    @Test
    void reconciliationFindsABalanceChangedBehindTheLedgersBack() {
        UUID walletId = walletService.create().id();
        walletService.apply(walletId, OperationType.DEPOSIT, money("100.00"), key());
        assertReconciled(reconciliation);

        jdbc.sql("UPDATE wallets SET balance = balance + 1 WHERE id = :id").param("id", walletId).update();
        try {
            ReconciliationReport report = reconciliation.run();
            assertThat(report.clean()).isFalse();
            assertThat(report.mismatchCount()).isEqualTo(1);
            assertThat(report.mismatches()).singleElement().satisfies(mismatch -> {
                assertThat(mismatch.walletId()).isEqualTo(walletId);
                assertThat(mismatch.walletAvailable()).isEqualByComparingTo("101.00");
                assertThat(mismatch.ledgerAvailable()).isEqualByComparingTo("100.00");
            });
            assertThat(mvc.get().uri("/actuator/reconciliation")).hasStatus(HttpStatus.OK)
                    .bodyJson().extractingPath("$.mismatches[0].walletId").isEqualTo(walletId.toString());
        } finally {
            jdbc.sql("UPDATE wallets SET balance = balance - 1 WHERE id = :id").param("id", walletId).update();
        }

        assertReconciled(reconciliation);
        assertThat(mvc.get().uri("/actuator/reconciliation")).hasStatus(HttpStatus.OK)
                .bodyJson().extractingPath("$.mismatchCount").isEqualTo(0);
    }

    @Test
    void reconciliationCountsHeldMoneyAndCreditShards() {
        UUID walletId = walletService.create(4).id();
        walletService.apply(walletId, OperationType.DEPOSIT, money("40.00"), key());
        holdService.authorize(walletId, money("15.00"), TTL, key());
        assertReconciled(reconciliation);

        jdbc.sql("UPDATE wallet_credit_shards SET amount = amount + 0.01 WHERE wallet_id = :id AND shard = 0")
                .param("id", walletId).update();
        try {
            assertThat(reconciliation.run().mismatches()).extracting(ReconciliationReport.Mismatch::walletId)
                    .containsExactly(walletId);
        } finally {
            jdbc.sql("UPDATE wallet_credit_shards SET amount = amount - 0.01 WHERE wallet_id = :id AND shard = 0")
                    .param("id", walletId).update();
        }
        assertReconciled(reconciliation);
    }

    private List<String> entryTypes(UUID walletId) {
        return jdbc.sql("""
                        SELECT e.type FROM ledger_entries e
                        WHERE EXISTS (SELECT 1 FROM ledger_postings p WHERE p.entry_id = e.id AND p.wallet_id = :id)
                        """)
                .param("id", walletId).query(String.class).list();
    }

    private List<org.assertj.core.groups.Tuple> postingsOfHold(UUID holdId, String type) {
        return jdbc.sql("""
                        SELECT p.account, p.amount FROM ledger_postings p JOIN ledger_entries e ON e.id = p.entry_id
                        WHERE e.hold_id = :holdId AND e.type = :type
                        """)
                .param("holdId", holdId).param("type", type)
                .query((rs, i) -> tuple(rs.getString("account"), rs.getBigDecimal("amount")))
                .list();
    }

    private BigDecimal ledgerBalance(UUID walletId, String account) {
        return jdbc.sql("SELECT COALESCE(sum(amount), 0) FROM ledger_postings WHERE wallet_id = :id AND account = :account")
                .param("id", walletId).param("account", account).query(BigDecimal.class).single();
    }

    private void deferBalanceChecks() {
        jdbc.sql("SET CONSTRAINTS ledger_entries_balanced, ledger_postings_balanced DEFERRED").update();
    }

    private UUID insertEntry() {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO ledger_entries (id, type, created_at) VALUES (:id, 'DEPOSIT', now())")
                .param("id", id).update();
        return id;
    }

    private void insertPosting(UUID entry, int line, UUID walletId, String account, String amount) {
        jdbc.sql("""
                        INSERT INTO ledger_postings (entry_id, line, wallet_id, account, amount)
                        VALUES (:entry, :line, :wallet, :account, :amount)
                        """)
                .param("entry", entry).param("line", line).param("wallet", walletId)
                .param("account", account).param("amount", new BigDecimal(amount))
                .update();
    }

    private static BigDecimal money(String amount) {
        return new BigDecimal(amount);
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
