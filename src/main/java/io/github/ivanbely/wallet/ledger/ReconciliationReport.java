package io.github.ivanbely.wallet.ledger;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Result of comparing every wallet's stored balance with the sum of its postings, read from one snapshot.
 *
 * @param mismatchCount all wallets that disagree; {@code mismatches} lists only the first few of them
 * @param ledgerTotal   sum of all postings; anything but zero means an unbalanced entry got in
 * @param external      EXTERNAL balance: minus the money deposited and not withdrawn
 * @param settlement    SETTLEMENT balance: everything captured from holds
 */
public record ReconciliationReport(OffsetDateTime checkedAt, long walletsChecked, long mismatchCount,
                                   List<Mismatch> mismatches, BigDecimal ledgerTotal, BigDecimal external,
                                   BigDecimal settlement) {

    public boolean clean() {
        return mismatchCount == 0 && ledgerTotal.signum() == 0;
    }

    /** {@code wallet*} is what the wallet row (plus credit shards) says, {@code ledger*} is the sum of postings. */
    public record Mismatch(UUID walletId, BigDecimal walletAvailable, BigDecimal ledgerAvailable,
                           BigDecimal walletHeld, BigDecimal ledgerHeld) {
    }
}
