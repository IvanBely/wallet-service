package io.github.ivanbely.wallet.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Read-only and lock-free, so it may run on every instance; the result is exported as a metric. */
@Component
@ConditionalOnProperty(name = "wallet.reconciliation.enabled", havingValue = "true", matchIfMissing = true)
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final Reconciliation reconciliation;

    public ReconciliationJob(Reconciliation reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(fixedDelayString = "${wallet.reconciliation.interval:5m}",
            initialDelayString = "${wallet.reconciliation.initial-delay:1m}")
    public void reconcile() {
        ReconciliationReport report = reconciliation.run();
        if (report.clean()) {
            log.info("Reconciliation clean: {} wallets agree with the ledger", report.walletsChecked());
        } else {
            log.error("Reconciliation found {} wallets that disagree with the ledger (ledger total {}), first: {}",
                    report.mismatchCount(), report.ledgerTotal(), report.mismatches());
        }
    }
}
