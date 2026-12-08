package io.github.ivanbely.wallet.ledger;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Checks that the balances the service serves agree with the ledger.
 *
 * <p>All queries run in one REPEATABLE READ transaction, i.e. on one snapshot. A balance change and its ledger
 * entry are committed together, so a snapshot sees both or neither, and reconciliation can run under full
 * traffic without false alarms and without locking anything.
 *
 * <p>It is a full scan of the postings. That is fine for this project; with a large ledger it would keep a
 * checkpoint per wallet (balance as of some posting) and only add up what came after it.
 */
@Service
public class Reconciliation {

    static final int SAMPLE_SIZE = 20;

    private final JdbcClient jdbc;
    private final TransactionTemplate snapshot;
    private final Clock clock;
    private final Timer timer;
    private final AtomicLong lastMismatches = new AtomicLong();

    public Reconciliation(JdbcClient jdbc, PlatformTransactionManager transactionManager, Clock clock,
                          MeterRegistry meterRegistry) {
        this.jdbc = jdbc;
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshot.setReadOnly(true);
        this.clock = clock;
        this.timer = meterRegistry.timer("wallet.reconciliation");
        Gauge.builder("wallet.reconciliation.mismatches", lastMismatches, AtomicLong::get)
                .description("Wallets whose balance disagreed with the ledger at the last reconciliation")
                .register(meterRegistry);
    }

    public ReconciliationReport run() {
        ReconciliationReport report = timer.record(() -> snapshot.execute(status -> reconcile()));
        lastMismatches.set(report.mismatchCount() + (report.ledgerTotal().signum() == 0 ? 0 : 1));
        return report;
    }

    private ReconciliationReport reconcile() {
        OffsetDateTime checkedAt = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        List<MismatchRow> rows = jdbc.sql("""
                        WITH ledger AS (
                            SELECT wallet_id,
                                   sum(amount) FILTER (WHERE account = 'AVAILABLE') AS available,
                                   sum(amount) FILTER (WHERE account = 'HELD') AS held
                            FROM ledger_postings
                            WHERE wallet_id IS NOT NULL
                            GROUP BY wallet_id
                        ), parked AS (
                            SELECT wallet_id, sum(amount) AS amount FROM wallet_credit_shards GROUP BY wallet_id
                        ), actual AS (
                            SELECT w.id, w.balance - w.held + COALESCE(p.amount, 0) AS available, w.held
                            FROM wallets w LEFT JOIN parked p ON p.wallet_id = w.id
                        )
                        SELECT a.id AS wallet_id,
                               a.available AS wallet_available, COALESCE(l.available, 0) AS ledger_available,
                               a.held AS wallet_held, COALESCE(l.held, 0) AS ledger_held,
                               count(*) OVER () AS total
                        FROM actual a LEFT JOIN ledger l ON l.wallet_id = a.id
                        WHERE a.available <> COALESCE(l.available, 0) OR a.held <> COALESCE(l.held, 0)
                        ORDER BY a.id
                        LIMIT :limit
                        """)
                .param("limit", SAMPLE_SIZE)
                .query(MismatchRow.class)
                .list();
        long wallets = jdbc.sql("SELECT count(*) FROM wallets").query(Long.class).single();
        Totals totals = jdbc.sql("""
                        SELECT COALESCE(sum(amount), 0) AS total,
                               COALESCE(sum(amount) FILTER (WHERE account = 'EXTERNAL'), 0) AS external,
                               COALESCE(sum(amount) FILTER (WHERE account = 'SETTLEMENT'), 0) AS settlement
                        FROM ledger_postings
                        """)
                .query(Totals.class)
                .single();
        long mismatchCount = rows.isEmpty() ? 0 : rows.getFirst().total();
        return new ReconciliationReport(checkedAt, wallets, mismatchCount,
                rows.stream().map(MismatchRow::toMismatch).toList(),
                totals.total(), totals.external(), totals.settlement());
    }

    private record MismatchRow(UUID walletId, BigDecimal walletAvailable, BigDecimal ledgerAvailable,
                               BigDecimal walletHeld, BigDecimal ledgerHeld, long total) {

        ReconciliationReport.Mismatch toMismatch() {
            return new ReconciliationReport.Mismatch(walletId, walletAvailable, ledgerAvailable, walletHeld,
                    ledgerHeld);
        }
    }

    private record Totals(BigDecimal total, BigDecimal external, BigDecimal settlement) {
    }
}
