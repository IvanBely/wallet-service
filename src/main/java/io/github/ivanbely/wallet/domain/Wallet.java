package io.github.ivanbely.wallet.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * {@code balance} includes credits still parked in shards; {@code held} is reserved by active holds and cannot
 * be spent until they are captured, voided or expire. {@code dailyLimit} (null: no limit) caps what can be sent
 * out per day; {@code debitedToday} is what has been sent out or held today.
 */
public record Wallet(UUID id, BigDecimal balance, BigDecimal held, int creditShards, BigDecimal dailyLimit,
                     BigDecimal debitedToday, OffsetDateTime createdAt, OffsetDateTime updatedAt) {

    public BigDecimal available() {
        return balance.subtract(held);
    }

    /** What can still be sent out today, or null without a limit. */
    public BigDecimal dailyLimitRemaining() {
        return dailyLimit == null ? null : dailyLimit.subtract(debitedToday).max(BigDecimal.ZERO);
    }
}
