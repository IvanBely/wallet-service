package io.github.ivanbely.wallet.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record Operation(
        UUID id,
        UUID walletId,
        OperationType type,
        BigDecimal amount,
        BigDecimal balanceAfter,
        UUID transferId,
        UUID holdId,
        OffsetDateTime createdAt) {

    /** Same business request: used to tell a retry from a reused idempotency key. */
    public boolean sameRequestAs(UUID walletId, OperationType type, BigDecimal amount) {
        return this.walletId.equals(walletId) && this.type == type && this.amount.compareTo(amount) == 0;
    }
}
