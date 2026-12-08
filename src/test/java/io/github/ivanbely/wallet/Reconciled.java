package io.github.ivanbely.wallet;

import io.github.ivanbely.wallet.ledger.Reconciliation;
import io.github.ivanbely.wallet.ledger.ReconciliationReport;

import static org.assertj.core.api.Assertions.assertThat;

final class Reconciled {

    private Reconciled() {
    }

    /** Every wallet in the (shared) test database agrees with the ledger. */
    static void assertReconciled(Reconciliation reconciliation) {
        ReconciliationReport report = reconciliation.run();
        assertThat(report.clean()).as("reconciliation: %s", report).isTrue();
    }
}
